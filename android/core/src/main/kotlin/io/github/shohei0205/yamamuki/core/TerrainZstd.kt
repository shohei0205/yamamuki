// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import com.github.luben.zstd.Zstd
import com.github.luben.zstd.ZstdException

/** 地形タイルの本文(NQZ1・NDZ1)の Zstandard を展開する。zstd-jni を使う。 */
internal object TerrainZstd {
    /** フレームがちょうど 1 つで、展開後の長さが [length] のときだけ中身を返す。ほかは例外にする。 */
    fun decompress(frame: ByteArray, length: Int): ByteArray {
        try {
            if (Zstd.findFrameCompressedSize(frame) != frame.size.toLong()) {
                throw TerrainDataException("Zstandard のフレームが 1 つではありません")
            }
            val out = Zstd.decompress(frame, length)
            if (out.size != length) throw TerrainDataException("Zstandard を展開した長さが合いません")
            return out
        } catch (e: ZstdException) {
            throw TerrainDataException("Zstandard の本文を展開できません", e)
        } catch (e: UnsatisfiedLinkError) {
            throw TerrainDataException("Zstandard を展開する仕組みを読み込めません", e)
        }
    }
}
