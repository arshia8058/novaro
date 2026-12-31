package io.github.arshia8058.novaro

import io.github.arshia8058.novaro.platform.ConnectInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrPayloadTest {

    @Test
    fun roundTrip() {
        val info = ConnectInfo(
            host = "192.168.1.5",
            port = 53317,
            code = "ABCD2345",
            deviceName = "Phone",
            hotspotSsid = "Novaro-AB",
            hotspotPassword = "secret123",
        )
        assertEquals(info, ConnectInfo.parse(info.toQrPayload()))
    }

    @Test
    fun malformedEscapesDoNotCrash() {
        // Regression: URLDecoder throws on invalid escapes; scanning a
        // foreign QR must return null, not crash the app.
        assertNull(ConnectInfo.parse("novaro://connect?host=%zz&port=1&code=x"))
        assertNull(ConnectInfo.parse("novaro://connect?host=1.2.3.4&port=%&code=x"))
        assertNull(ConnectInfo.parse("https://example.com"))
        assertNull(ConnectInfo.parse("novaro://connect?host=1.2.3.4&port=99999&code=x"))
    }
}
