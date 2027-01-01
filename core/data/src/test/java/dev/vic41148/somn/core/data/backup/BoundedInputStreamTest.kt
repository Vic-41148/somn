package dev.vic41148.somn.core.data.backup

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class BoundedInputStreamTest {

    @Test
    fun smallInputReadsFully() {
        val data = ByteArray(1024) { it.toByte() }
        val out = BoundedInputStream(ByteArrayInputStream(data), 2048).readBytes()
        assertThat(out).isEqualTo(data)
    }

    @Test
    fun oversizedInputThrows() {
        val data = ByteArray(3000)
        assertThrows(IOException::class.java) {
            BoundedInputStream(ByteArrayInputStream(data), 2048).readBytes()
        }
    }

    @Test
    fun readBoundedTextRespectsCap() {
        val text = "x".repeat(100)
        assertThat(
            ByteArrayInputStream(text.toByteArray()).readBoundedText(200, Charsets.UTF_8)
        ).isEqualTo(text)
        assertThrows(IOException::class.java) {
            ByteArrayInputStream(text.toByteArray()).readBoundedText(50, Charsets.UTF_8)
        }
    }

    @Test
    fun singleByteReadReadsUpToCapAndThrowsPastCap() {
        val exact = BoundedInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3)
        assertThat(exact.read()).isEqualTo(1)
        assertThat(exact.read()).isEqualTo(2)
        assertThat(exact.read()).isEqualTo(3)
        assertThat(exact.read()).isEqualTo(-1)

        val over = BoundedInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)), 3)
        assertThat(over.read()).isEqualTo(1)
        assertThat(over.read()).isEqualTo(2)
        assertThat(over.read()).isEqualTo(3)
        assertThrows(IOException::class.java) { over.read() }
    }
}
