package com.galleryai.composition.cloud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudPrivacySanitizerSensitiveTest {

    @Test
    fun `isSensitiveSource blocks private hidden and trash album paths`() {
        assertTrue(CloudPrivacySanitizer.isSensitiveSource("content://media/external/images/media/.private/123"))
        assertTrue(CloudPrivacySanitizer.isSensitiveSource("file:///storage/emulated/0/DCIM/.Hidden/img.jpg"))
        assertTrue(CloudPrivacySanitizer.isSensitiveSource("file:///storage/emulated/0/Pictures/Locked_Album/1.jpg"))
        assertTrue(CloudPrivacySanitizer.isSensitiveSource("content://media/.trash/99"))
        assertFalse(CloudPrivacySanitizer.isSensitiveSource("content://media/external/images/media/1048"))
        assertFalse(CloudPrivacySanitizer.isSensitiveSource(null))
    }
}
