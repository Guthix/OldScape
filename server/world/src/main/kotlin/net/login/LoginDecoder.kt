/*
 * Copyright 2018-2021 Guthix
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.guthix.oldscape.server.net.login

import io.guthix.buffer.readString0CP1252
import io.guthix.buffer.readStringCP1252
import io.guthix.js5.util.XTEA_KEY_SIZE
import io.guthix.js5.util.xteaDecrypt
import io.guthix.oldscape.server.net.IsaacRandom
import io.guthix.oldscape.server.net.IsaacRandomPair
import io.guthix.oldscape.server.world.entity.ClientSettings
import io.guthix.oldscape.server.world.entity.MachineSettings
import io.netty.buffer.ByteBuf
import io.netty.buffer.ByteBufUtil
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.ByteToMessageDecoder
import org.slf4j.LoggerFactory
import java.io.IOException
import java.math.BigInteger

class LoginDecoder(
    private val archiveCount: Int,
    private val rsaPrivateKey: BigInteger,
    private val rsaMod: BigInteger
) : ByteToMessageDecoder() {
    companion object {
        private val logger = LoggerFactory.getLogger(LoginDecoder::class.java)
    }
    override fun decode(ctx: ChannelHandlerContext, inc: ByteBuf, out: MutableList<Any>) {
        try {
            if (!inc.isReadable(3)) return
            inc.markReaderIndex()
            // DEBUG: dump first bytes if loginType doesn't match expected opcodes (14,15,16,18)
            try {
                val first = inc.getUnsignedByte(inc.readerIndex()).toInt()
                if (first !in listOf(14, 15, 16, 18)) {
                    val n = minOf(inc.readableBytes(), 64)
                    val hex = ByteBufUtil.hexDump(inc, inc.readerIndex(), n)
                    logger.debug("[LoginDecoder] remote={} first={} hex={}", ctx.channel().remoteAddress(), first, hex)
                }
            } catch (t: Throwable) {
                logger.debug("[LoginDecoder] debug dump failed: {}", t.toString())
            }
            val loginType = LoginType.find(inc.readUnsignedByte().toInt())
        val size = inc.readUnsignedShort()
        if (!inc.isReadable(size)) {
            inc.resetReaderIndex()
            return
        }
        val revision = inc.readInt()
        if (inc.readInt() != 1) throw IOException(
            "Error while decoding login header."
        )
        inc.readByte() // param
        val encryptedSize = inc.readUnsignedShort()
        val rsaBuf = inc.decipherRsa(rsaPrivateKey, rsaMod, encryptedSize)
        val encCheck = try { rsaBuf.readUnsignedByte().toInt() } catch (t: Throwable) { logger.error("[LoginDecoder] failed reading encCheck", t); throw IOException("Error while decoding RSA block.") }
        if (encCheck != 1) {
            val readable = minOf(rsaBuf.readableBytes(), 64)
            val decHex = ByteBufUtil.hexDump(rsaBuf, rsaBuf.readerIndex(), readable)
            logger.error("[LoginDecoder] RSA keys didn't match, first byte was {}. Decrypted hex(first {} bytes)={}", encCheck, readable, decHex)
            throw IOException("RSA keys didn't match, first byte was $encCheck.")
        }
        val encodeSeed = IntArray(XTEA_KEY_SIZE) { rsaBuf.readInt() }
        val sessionId = rsaBuf.readLong()
        val authType = rsaBuf.readUnsignedByte().toInt()
        when (authType) {
            2 -> rsaBuf.skipBytes(4)
            1, 3 -> {
                rsaBuf.readUnsignedMedium() //Authenticator code
                rsaBuf.skipBytes(1)
            }
            0 -> { //Trusted computer
                rsaBuf.readInt() //?
            }
        }
        val password = rsaBuf.readStringCP1252()
        val xteaData = inc.xteaDecrypt(encodeSeed)
        val userName = xteaData.readStringCP1252()
        val clientSettings = xteaData.decodeClientSettings()
        val uniqueId = ByteArray(24) { // unique id stored in random.dat
            xteaData.readByte()
        }
        xteaData.readStringCP1252() // param
        xteaData.readInt() // param
        val machineSettings = xteaData.decodeMachineSettings()
        xteaData.readUnsignedByte()
        xteaData.readInt()
        val crcs = IntArray(archiveCount) {
            xteaData.readInt()
        }
        val decodeSeed = IntArray(XTEA_KEY_SIZE) { encodeSeed[it] + 50 }
        val isaacPair = IsaacRandomPair(IsaacRandom(decodeSeed), IsaacRandom(encodeSeed))
        out.add(
            LoginRequest(
                loginType, revision, authType, sessionId, uniqueId, userName, password, clientSettings,
                machineSettings, crcs, isaacPair, ctx
            )
        )
        } catch (t: Throwable) {
            logger.error("[LoginDecoder] decode failed", t)
            try { inc.resetReaderIndex() } catch (_: Throwable) {}
            return
        }
    }

    private fun ByteBuf.decipherRsa(exp: BigInteger, mod: BigInteger, size: Int): ByteBuf {
        val bytes = ByteArray(size)
        readBytes(bytes)
        try {
            val encHex = ByteBufUtil.hexDump(bytes, 0, minOf(bytes.size, 64))
            logger.debug("[LoginDecoder] RSA encrypted bytes(first {} bytes)={}", minOf(bytes.size, 64), encHex)
            // Use unsigned BigInteger constructor to avoid sign issues
            val out = BigInteger(1, bytes).modPow(exp, mod).toByteArray()
            // strip leading zero if present (BigInteger may add it to indicate positive number)
            val result = if (out.isNotEmpty() && out[0].toInt() == 0) out.copyOfRange(1, out.size) else out
            val firstByte = if (result.isNotEmpty()) result[0].toInt() else -1
            logger.debug("[LoginDecoder] RSA decrypted bytes size={} firstByte={}", result.size, firstByte)
            return Unpooled.wrappedBuffer(result)
        } catch (t: Throwable) {
            val max = minOf(bytes.size, 512)
            val hex = ByteBufUtil.hexDump(bytes, 0, max)
            logger.error("[LoginDecoder] RSA decipher failed: size={} exception={} bytes(first {} bytes)={} ", size, t.toString(), max, hex)
            throw t
        }
    }

    private fun ByteBuf.decodeClientSettings(): ClientSettings {
        val bitPack = readUnsignedByte().toInt()
        val isResizable = bitPack >= 2
        val lowMemory = bitPack % 2 == 1
        val width = readUnsignedShort()
        val height = readUnsignedShort()
        return ClientSettings(isResizable, lowMemory, width, height)
    }

    private fun ByteBuf.decodeMachineSettings(): MachineSettings {
        val check = readUnsignedByte().toInt()
        if (check != 8) throw IOException(
            "First byte of machine settings decoding should be 8 but was $check."
        )
        val operatingSystem = MachineSettings.OperatingSystem.get(readUnsignedByte().toInt())
        val is64Bit = readUnsignedByte().toInt() == 1
        val osVersion = getOsVersion(operatingSystem, readUnsignedShort())
        val javaVendor = MachineSettings.JavaVendor.get(readUnsignedByte().toInt())
        val javaVersionMajor = readUnsignedByte().toInt()
        val javaVersionMinor = readUnsignedByte().toInt()
        val javaVersionPatch = readUnsignedByte().toInt()
        readUnsignedByte()
        val maxMemory = readUnsignedShort()
        val availableProcessors = readUnsignedByte().toInt()
        skipBytes(5)
        readString0CP1252()
        readString0CP1252()
        readString0CP1252()
        readString0CP1252()
        skipBytes(3)
        readString0CP1252()
        readString0CP1252()
        skipBytes(18)
        readString0CP1252()
        return MachineSettings(
            operatingSystem, is64Bit, osVersion, javaVendor, javaVersionMajor, javaVersionMinor,
            javaVersionPatch, maxMemory, availableProcessors
        )
    }

    private fun getOsVersion(os: MachineSettings.OperatingSystem, opcode: Int): String {
        return when (os) {
            MachineSettings.OperatingSystem.WINDOWS -> when (opcode) {
                1 -> "4.0"
                2 -> "4.1"
                3 -> "4.9"
                4 -> "5.0"
                5 -> "5.1"
                6 -> "6.0"
                7 -> "6.1"
                8 -> "5.2"
                9 -> "6.2"
                10 -> "6.3"
                11 -> "10.0"
                else -> "$opcode"
            }
            MachineSettings.OperatingSystem.OSX -> when (opcode) {
                20 -> "10.4"
                21 -> "10.5"
                22 -> "10.6"
                23 -> "10.7"
                24 -> "10.8"
                25 -> "10.9"
                26 -> "10.10"
                27 -> "10.11"
                28 -> "10.12"
                39 -> "10.13"
                else -> "$opcode"
            }
            else -> "$opcode"
        }
    }
}