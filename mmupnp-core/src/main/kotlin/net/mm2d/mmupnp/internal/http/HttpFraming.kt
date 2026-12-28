/*
 * Copyright 2026 OHMAE Ryosuke
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package net.mm2d.mmupnp.internal.http

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import kotlin.time.Duration
import kotlin.time.TimeMark

/**
 * RFC 9112 §6.3 および §8 に従う HTTP/1.x メッセージ読み取り・フレーミング処理。
 */
internal object HttpFraming {
    private const val MAX_HEADER_LINES: Int = 128
    private const val MAX_INTERIM_RESPONSES: Int = 5

    /**
     * 入力ストリームから HTTP リクエストを読み取る。
     */
    fun readRequest(
        input: InputStream,
        maxHeaderBytes: Int,
        maxBodyBytes: Int,
        deadline: DeadlineGuard? = null,
    ): HttpRequest {
        val stream = input as? BufferedInputStream ?: BufferedInputStream(input)
        val headerBlock = readHeaderBlock(
            input = stream,
            maxHeaderBytes = maxHeaderBytes,
            deadline = deadline,
        )
        val requestLineParts = headerBlock.startLine.split(' ')
        if (requestLineParts.size != 3) {
            throw HttpProtocolException("Malformed HTTP request line: ${headerBlock.startLine}")
        }
        val method = requestLineParts[0]
        val target = requestLineParts[1]
        val version = HttpVersion.parse(requestLineParts[2])
        if (method.isEmpty() || target.isEmpty()) {
            throw HttpProtocolException("Empty method or target in request line")
        }
        val body = readBody(
            input = stream,
            headers = headerBlock.headers,
            maxBodyBytes = maxBodyBytes,
            allowReadUntilEof = false,
            deadline = deadline,
        )
        return HttpRequest(
            method = method,
            target = target,
            version = version,
            headers = headerBlock.headers,
            body = body,
        )
    }

    /**
     * 入力ストリームから HTTP レスポンスを読み取る。
     *
     * RFC 9110 §15.2.1 に従い、`100 Continue` 等の 1xx 中間応答（`101 Switching Protocols` を除く）を
     * 受信した場合は最終応答まで読み飛ばす。無限ループ防止のため最大 [MAX_INTERIM_RESPONSES] 回に制限する。
     */
    fun readResponse(
        input: InputStream,
        isHeadRequest: Boolean,
        maxHeaderBytes: Int,
        maxBodyBytes: Int,
        deadline: DeadlineGuard? = null,
    ): HttpResponse {
        val stream = input as? BufferedInputStream ?: BufferedInputStream(input)
        var interimCount = 0
        while (true) {
            val headerBlock = readHeaderBlock(
                input = stream,
                maxHeaderBytes = maxHeaderBytes,
                deadline = deadline,
            )
            val firstSpace = headerBlock.startLine.indexOf(' ')
            if (firstSpace <= 0) {
                throw HttpProtocolException("Malformed HTTP status line: ${headerBlock.startLine}")
            }
            val version = HttpVersion.parse(headerBlock.startLine.substring(0, firstSpace))
            val rest = headerBlock.startLine.substring(firstSpace + 1).trimStart()
            val secondSpace = rest.indexOf(' ')
            val statusText = if (secondSpace < 0) rest else rest.substring(0, secondSpace)
            val reasonPhrase = if (secondSpace < 0) "" else rest.substring(secondSpace + 1)
            val statusCode = statusText.toIntOrNull()
                ?: throw HttpProtocolException("Invalid HTTP status code: $statusText")
            if (statusCode !in 100..599) {
                throw HttpProtocolException("Out-of-range HTTP status code: $statusCode")
            }

            if (statusCode in 100..199 && statusCode != 101) {
                interimCount++
                if (interimCount > MAX_INTERIM_RESPONSES) {
                    throw HttpProtocolException("Too many HTTP 1xx interim responses: $interimCount")
                }
                continue
            }

            val hasNoBody = isHeadRequest ||
                statusCode == 101 ||
                statusCode == 204 ||
                statusCode == 304
            val body = if (hasNoBody) {
                ByteArray(0)
            } else {
                readBody(
                    input = stream,
                    headers = headerBlock.headers,
                    maxBodyBytes = maxBodyBytes,
                    allowReadUntilEof = true,
                    deadline = deadline,
                )
            }
            return HttpResponse(
                version = version,
                statusCode = statusCode,
                reasonPhrase = reasonPhrase,
                headers = headerBlock.headers,
                body = body,
            )
        }
    }

    private data class HeaderBlock(
        val startLine: String,
        val headers: HttpHeaders,
    )

    private fun readHeaderBlock(
        input: InputStream,
        maxHeaderBytes: Int,
        deadline: DeadlineGuard?,
    ): HeaderBlock {
        var totalBytes = 0
        val startLine = readLineStrict(
            input = input,
            remainingBudget = maxHeaderBytes,
            deadline = deadline,
        ) ?: throw HttpProtocolException("Unexpected EOF before HTTP start line")
        totalBytes += startLine.byteCount
        if (startLine.text.isEmpty()) {
            throw HttpProtocolException("Empty HTTP start line")
        }

        val entries = mutableListOf<Pair<String, String>>()
        while (true) {
            if (entries.size >= MAX_HEADER_LINES) {
                throw HttpProtocolException("Header count exceeds limit: $MAX_HEADER_LINES")
            }
            val line = readLineStrict(
                input = input,
                remainingBudget = maxHeaderBytes - totalBytes,
                deadline = deadline,
            ) ?: throw HttpProtocolException("Unexpected EOF in HTTP header block")
            totalBytes += line.byteCount
            if (line.text.isEmpty()) {
                break
            }
            val colon = line.text.indexOf(':')
            if (colon <= 0) {
                throw HttpProtocolException("Malformed HTTP header line: ${line.text}")
            }
            val name = line.text.substring(0, colon).trim()
            val value = line.text.substring(colon + 1).trim()
            if (name.isEmpty()) {
                throw HttpProtocolException("Empty HTTP header name")
            }
            entries.add(name to value)
        }
        return HeaderBlock(
            startLine = startLine.text,
            headers = HttpHeaders.fromList(entries),
        )
    }

    private fun readBody(
        input: InputStream,
        headers: HttpHeaders,
        maxBodyBytes: Int,
        allowReadUntilEof: Boolean,
        deadline: DeadlineGuard?,
    ): ByteArray {
        val transferEncodings = headers.getAll("Transfer-Encoding")
            .flatMap { it.split(',') }
            .map { it.trim().trim('"').lowercase() }
            .filter { it.isNotEmpty() }
        val contentLengths = headers.getAll("Content-Length")
            .flatMap { it.split(',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (transferEncodings.isNotEmpty() && contentLengths.isNotEmpty()) {
            throw HttpProtocolException(
                "Ambiguous HTTP message: both Transfer-Encoding and Content-Length are present",
            )
        }
        if (transferEncodings.isNotEmpty()) {
            if (transferEncodings != listOf("chunked")) {
                throw HttpProtocolException("Unsupported Transfer-Encoding: $transferEncodings")
            }
            return readChunkedBody(
                input = input,
                maxBodyBytes = maxBodyBytes,
                deadline = deadline,
            )
        }
        if (contentLengths.isNotEmpty()) {
            val parsed = parseContentLength(contentLengths, maxBodyBytes)
            return readFixedBody(
                input = input,
                length = parsed,
                deadline = deadline,
            )
        }
        if (!allowReadUntilEof) {
            return ByteArray(0)
        }
        return readUntilEof(
            input = input,
            maxBodyBytes = maxBodyBytes,
            deadline = deadline,
        )
    }

    private fun parseContentLength(
        values: List<String>,
        maxBodyBytes: Int,
    ): Int {
        val first = values.first()
        if (values.any { it != first }) {
            throw HttpProtocolException("Conflicting Content-Length headers: $values")
        }
        val length = first.toLongOrNull()
            ?: throw HttpProtocolException("Invalid Content-Length: $first")
        if (length < 0L) {
            throw HttpProtocolException("Negative Content-Length: $length")
        }
        if (length > maxBodyBytes.toLong()) {
            throw HttpProtocolException("Content-Length exceeds limit: $length > $maxBodyBytes")
        }
        return length.toInt()
    }

    /**
     * RFC 9112 §8 に従い、Content-Length バイト数に満たない EOF は不完全として拒否する。
     */
    private fun readFixedBody(
        input: InputStream,
        length: Int,
        deadline: DeadlineGuard?,
    ): ByteArray {
        if (length == 0) {
            return ByteArray(0)
        }
        val result = ByteArray(length)
        var offset = 0
        while (offset < length) {
            deadline?.applyRemainingTimeout()
            val read = input.read(result, offset, length - offset)
            if (read < 0) {
                throw HttpProtocolException(
                    "Incomplete HTTP body: expected $length bytes, got $offset bytes",
                )
            }
            offset += read
        }
        return result
    }

    /**
     * RFC 9112 §7.1 および §8 に従い、chunked ボディを厳密に読み取る。
     */
    private fun readChunkedBody(
        input: InputStream,
        maxBodyBytes: Int,
        deadline: DeadlineGuard?,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val chunkLineLimit = 4096
        while (true) {
            val sizeLine = readLineStrict(
                input = input,
                remainingBudget = chunkLineLimit,
                deadline = deadline,
            ) ?: throw HttpProtocolException("Incomplete chunked body: unexpected EOF before chunk size")
            val sizeToken = sizeLine.text.substringBefore(';').trim()
            if (sizeToken.isEmpty()) {
                throw HttpProtocolException("Malformed chunk size line: empty")
            }
            val chunkSizeLong = sizeToken.toLongOrNull(16)
                ?: throw HttpProtocolException("Malformed chunk size: $sizeToken")
            if (chunkSizeLong < 0L) {
                throw HttpProtocolException("Negative chunk size: $chunkSizeLong")
            }
            if (chunkSizeLong == 0L) {
                // 終端チャンク後のトレーラーと空行を読み切る（EOF で切れた場合は不完全）
                var trailerLines = 0
                while (true) {
                    val trailer = readLineStrict(
                        input = input,
                        remainingBudget = chunkLineLimit,
                        deadline = deadline,
                    ) ?: throw HttpProtocolException(
                        "Incomplete chunked body: missing terminating CRLF after 0-chunk",
                    )
                    if (trailer.text.isEmpty()) {
                        return output.toByteArray()
                    }
                    trailerLines++
                    if (trailerLines > MAX_HEADER_LINES) {
                        throw HttpProtocolException("Chunked trailer count exceeds limit")
                    }
                }
            }
            if (output.size().toLong() + chunkSizeLong > maxBodyBytes.toLong()) {
                throw HttpProtocolException("Chunked body exceeds limit: $maxBodyBytes")
            }
            val chunkBytes = readFixedBody(
                input = input,
                length = chunkSizeLong.toInt(),
                deadline = deadline,
            )
            output.write(chunkBytes)
            val afterChunk = readLineStrict(
                input = input,
                remainingBudget = 2,
                deadline = deadline,
            ) ?: throw HttpProtocolException("Incomplete chunked body: unexpected EOF after chunk data")
            if (afterChunk.text.isNotEmpty()) {
                throw HttpProtocolException("Missing CRLF after chunk data")
            }
        }
    }

    private fun readUntilEof(
        input: InputStream,
        maxBodyBytes: Int,
        deadline: DeadlineGuard?,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            deadline?.applyRemainingTimeout()
            val read = input.read(buffer)
            if (read < 0) {
                return output.toByteArray()
            }
            if (output.size() + read > maxBodyBytes) {
                throw HttpProtocolException("HTTP body exceeds limit: $maxBodyBytes")
            }
            output.write(buffer, 0, read)
        }
    }

    private data class ReadLineResult(
        val text: String,
        val byteCount: Int,
    )

    private fun readLineStrict(
        input: InputStream,
        remainingBudget: Int,
        deadline: DeadlineGuard?,
    ): ReadLineResult? {
        if (remainingBudget <= 0) {
            throw HttpProtocolException("HTTP header or chunk line exceeds size limit")
        }
        val bytes = ByteArrayOutputStream()
        var count = 0
        while (true) {
            deadline?.applyRemainingTimeout()
            val b = input.read()
            if (b < 0) {
                if (count == 0) {
                    return null
                }
                throw HttpProtocolException("Unexpected EOF before end of HTTP line")
            }
            count++
            if (count > remainingBudget) {
                throw HttpProtocolException("HTTP header or chunk line exceeds size limit")
            }
            if (b == '\n'.code) {
                val raw = bytes.toByteArray()
                val length = if (raw.isNotEmpty() && raw[raw.size - 1] == '\r'.code.toByte()) {
                    raw.size - 1
                } else {
                    raw.size
                }
                return ReadLineResult(
                    text = String(raw, 0, length, StandardCharsets.ISO_8859_1),
                    byteCount = count,
                )
            }
            bytes.write(b)
        }
    }
}

/**
 * ソケットの読取全体期限（トータルタイムアウト）を管理するガード。
 */
internal class DeadlineGuard(
    private val startedAt: TimeMark,
    private val totalTimeout: Duration,
    private val perReadTimeout: Duration,
    private val setSocketTimeoutMillis: (Int) -> Unit,
) {
    /**
     * 残り時間を確認し、超過していれば [SocketTimeoutException] を送出する。
     */
    fun applyRemainingTimeout() {
        val remaining = totalTimeout - startedAt.elapsedNow()
        if (remaining <= Duration.ZERO) {
            throw SocketTimeoutException("HTTP read exceeded total timeout: $totalTimeout")
        }
        val effective = minOf(remaining, perReadTimeout)
        val millis = effective.inWholeMilliseconds.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        setSocketTimeoutMillis(millis)
    }
}
