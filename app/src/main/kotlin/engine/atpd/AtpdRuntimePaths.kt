// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.atpd

object AtpdRuntimePaths {
    const val ROOT_DIR = "/data/adb/hurge"
    const val BIN_DIR = "$ROOT_DIR/bin"
    const val ATPD_BIN = "$ROOT_DIR/atpd"
    const val HONK_BIN = "$BIN_DIR/honk-core"
    const val ATP_CONF = "$ROOT_DIR/atp.conf"
    const val HONK_CONF = "$ROOT_DIR/config.dae"
    const val DATA_DIR = "$ROOT_DIR/data"
    const val RUN_DIR = "$ROOT_DIR/run"
    const val HONK_LOG = "$ROOT_DIR/honk.log"
    const val ATP_LOG = "$RUN_DIR/atp.log"
    const val ATPD_SOCKET = "$RUN_DIR/atpd.sock"
    const val BOOT_SCRIPT_DIR = "/data/adb/service.d"
    const val BOOT_SCRIPT = "$BOOT_SCRIPT_DIR/hurge_start.sh"
    const val ATPD_LIB_NAME = "libatpd.so"
    const val HONK_LIB_NAME = "libhonk_core.so"
}
