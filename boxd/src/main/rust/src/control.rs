use crate::{schedule::wall_millis, supervisor::Snapshot};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use std::{io, net::Ipv4Addr, time::Duration};
use subtle::ConstantTimeEq;
use tokio::{
    io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader},
    net::{TcpListener, TcpStream},
    sync::{mpsc, oneshot},
    time::{Instant, interval_at, timeout},
};

const MAX_LINE: usize = 16 * 1024;
const WRITE_TIMEOUT: Duration = Duration::from_secs(5);
const HEARTBEAT: Duration = Duration::from_secs(15);

#[derive(Clone, Copy, PartialEq)]
pub enum Method {
    Status,
    Watch,
    Start,
    Stop,
    Shutdown,
    Reload,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Envelope {
    token: String,
    id: String,
    method: String,
    params: Map<String, Value>,
}

enum Request {
    Call(String, Method),
    Invalid(String),
    Close,
}

fn valid_id(id: &str) -> bool {
    (1..=64).contains(&id.len())
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

fn authenticated(token: &str, supplied: &str) -> bool {
    let key: Result<&[u8; 64], _> = supplied.as_bytes().try_into();
    key.is_ok_and(|key| bool::from(token.as_bytes().ct_eq(key)))
}

fn parse(line: &[u8], token: &str) -> Request {
    if line.len() > MAX_LINE + 1 || !line.ends_with(b"\n") {
        return Request::Close;
    }
    let request = match serde_json::from_slice::<Envelope>(line) {
        Ok(request) => request,
        Err(_) => {
            if let Ok(value) = serde_json::from_slice::<Value>(line)
                && let (Some(key), Some(id)) = (value["token"].as_str(), value["id"].as_str())
                && authenticated(token, key)
                && valid_id(id)
            {
                return Request::Invalid(id.into());
            }
            return Request::Close;
        }
    };
    if !authenticated(token, &request.token) || !valid_id(&request.id) {
        return Request::Close;
    }
    let method = match request.method.as_str() {
        "status" => Method::Status,
        "watch" => Method::Watch,
        "start" => Method::Start,
        "stop" => Method::Stop,
        "shutdown" => Method::Shutdown,
        "reload" => Method::Reload,
        _ => return Request::Invalid(request.id),
    };
    if !request.params.is_empty() {
        return Request::Invalid(request.id);
    }
    Request::Call(request.id, method)
}

pub struct Call {
    pub method: Method,
    pub reply: oneshot::Sender<Reply>,
}

#[derive(Clone, Serialize)]
pub struct Event {
    pub seq: u64,
    #[serde(rename = "type")]
    pub kind: &'static str,
    pub snapshot: Snapshot,
    pub detail: Option<String>,
}

pub struct Reply {
    pub snapshot: Snapshot,
    pub error: Option<(&'static str, String)>,
    pub events: Option<mpsc::UnboundedReceiver<Event>>,
}

pub fn bind(port: u16) -> io::Result<TcpListener> {
    let socket = socket2::Socket::new(
        socket2::Domain::IPV4,
        socket2::Type::STREAM,
        Some(socket2::Protocol::TCP),
    )?;
    socket.set_reuse_address(true)?;
    socket.set_nonblocking(true)?;
    socket.bind(&std::net::SocketAddrV4::new(Ipv4Addr::LOCALHOST, port).into())?;
    socket.listen(8)?;
    TcpListener::from_std(socket.into())
}

pub async fn serve(
    socket: TcpStream,
    token: String,
    commands: mpsc::Sender<Call>,
) -> io::Result<()> {
    let (reader, mut writer) = socket.into_split();
    let mut reader = BufReader::new(reader);
    let mut line = Vec::new();
    timeout(
        Duration::from_secs(3),
        (&mut reader)
            .take((MAX_LINE + 1) as u64)
            .read_until(b'\n', &mut line),
    )
    .await??;
    let (id, reply) = match parse(&line, &token) {
        Request::Call(id, method) => {
            let (reply, response) = oneshot::channel();
            if commands.send(Call { method, reply }).await.is_err() {
                return Ok(());
            }
            match response.await {
                Ok(reply) => (id, reply),
                Err(_) => return Ok(()),
            }
        }
        Request::Invalid(id) => {
            return write_line(&mut writer, json!({"id":id,"ok":false,
                "error":{"code":"invalid_request","message":"invalid control request"},"snapshot":null})).await;
        }
        Request::Close => return Ok(()),
    };
    let response = match reply.error {
        Some((code, message)) => json!({"id":id,"ok":false,
            "error":{"code":code,"message":message},"snapshot":reply.snapshot}),
        None => json!({"id":id,"ok":true,"snapshot":reply.snapshot}),
    };
    write_line(&mut writer, response).await?;
    let Some(mut events) = reply.events else {
        return Ok(());
    };
    let mut heartbeats = interval_at(Instant::now() + HEARTBEAT, HEARTBEAT);
    let mut unused = [0; 1];
    loop {
        let response = tokio::select! {
            biased;
            peer = reader.read(&mut unused) => { peer?; break; }
            _ = heartbeats.tick() => json!({"heartbeat":wall_millis()}),
            event = events.recv() => match event {
                Some(event) => json!({"event":event}),
                None => break,
            }
        };
        tokio::select! {
            biased;
            peer = reader.read(&mut unused) => { peer?; break; }
            result = write_line(&mut writer, response) => result?,
        }
    }
    Ok(())
}

async fn write_line(writer: &mut tokio::net::tcp::OwnedWriteHalf, value: Value) -> io::Result<()> {
    let mut bytes = serde_json::to_vec(&value)?;
    bytes.push(b'\n');
    timeout(WRITE_TIMEOUT, writer.write_all(&bytes)).await?
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn authenticates_and_parses_one_bounded_line() {
        let token = "a".repeat(64);
        let line = format!(
            "{{\"token\":\"{token}\",\"id\":\"A._-1\",\"method\":\"watch\",\"params\":{{}}}}\n"
        );
        assert!(
            matches!(parse(line.as_bytes(), &token), Request::Call(ref id, Method::Watch) if id == "A._-1")
        );
        assert!(matches!(
            parse(line.as_bytes(), &"b".repeat(64)),
            Request::Close
        ));
        assert!(matches!(
            parse(line.trim_end().as_bytes(), &token),
            Request::Close
        ));
        assert!(matches!(
            parse(line.replace("A._-1", "invalid id").as_bytes(), &token),
            Request::Close
        ));
        assert!(matches!(
            parse(line.replace("watch", "other").as_bytes(), &token),
            Request::Invalid(_)
        ));
        let long = format!("{}{}\n", " ".repeat(MAX_LINE), line.trim_end());
        assert!(matches!(parse(long.as_bytes(), &token), Request::Close));
        assert!(!authenticated(&token, &token[..63]));
    }
}
