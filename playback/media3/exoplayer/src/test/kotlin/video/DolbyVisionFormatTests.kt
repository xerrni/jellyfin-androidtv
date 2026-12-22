package org.jellyfin.playback.media3.exoplayer.video

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs

class DolbyVisionFormatTests : FunSpec({
	val hevcParameterSets = byteArrayOf(0, 0, 0, 1, 0x40, 1)
	val av1Configuration = byteArrayOf(0x81.toByte(), 0x0d, 0x4c, 0)

	fun createFormat(mimeType: String, codecs: String?, initializationData: ByteArray?): Format = Format.Builder()
		.setSampleMimeType(mimeType)
		.setCodecs(codecs)
		.setInitializationData(listOfNotNull(initializationData))
		.build()

	fun createDolbyVision(codecs: String?, initializationData: ByteArray? = hevcParameterSets) =
		createFormat(MimeTypes.VIDEO_DOLBY_VISION, codecs, initializationData)

	test("AV1 video with an HEVC Dolby Vision profile uses the AV1 profile") {
		val format = createDolbyVision("dvhe.08.10", av1Configuration)

		DolbyVisionProfile7Support.entries.forEach { support ->
			val result = format.withPlayableDolbyVision(support)
			result.sampleMimeType shouldBe MimeTypes.VIDEO_DOLBY_VISION
			result.codecs shouldBe "dav1.10.10"
			result.isHevcDolbyVision shouldBe false
			result.isAv1DolbyVision shouldBe true
			result.buildUpon().setInitializationData(null).build().isAv1DolbyVision shouldBe true
		}
	}

	test("AV1 video with the AV1 Dolby Vision profile is unchanged") {
		val format = createDolbyVision("dav1.10.06", av1Configuration)

		format.withPlayableDolbyVision(DolbyVisionProfile7Support.BASE_LAYER) shouldBeSameInstanceAs format
	}

	test("Profile 7 is unchanged when the device can play it") {
		val format = createDolbyVision("dvhe.07.06")

		format.withPlayableDolbyVision(DolbyVisionProfile7Support.NATIVE) shouldBeSameInstanceAs format
	}

	test("Converted profile 7 uses the profile 8 decoder") {
		val result = createDolbyVision("dvhe.07.06").withPlayableDolbyVision(DolbyVisionProfile7Support.CONVERT_TO_PROFILE_8)

		result.sampleMimeType shouldBe MimeTypes.VIDEO_DOLBY_VISION
		result.codecs shouldBe "dvhe.08.06"
		result.isHevcDolbyVision shouldBe true
	}

	test("Profile 7 falls back to the HEVC base layer") {
		val result = createDolbyVision("dvhe.07.06").withPlayableDolbyVision(DolbyVisionProfile7Support.BASE_LAYER)

		result.sampleMimeType shouldBe MimeTypes.VIDEO_H265
		result.codecs shouldBe null
		result.initializationData.single() shouldBe hevcParameterSets
		result.isHevcDolbyVision shouldBe false
	}

	test("Other profiles are unchanged") {
		listOf("dvhe.05.06", "dvhe.08.06", "dvh1.08.06", "dvav.09.05", "invalid", null).forEach { codecs ->
			val format = createDolbyVision(codecs)
			format.withPlayableDolbyVision(DolbyVisionProfile7Support.BASE_LAYER) shouldBeSameInstanceAs format
		}
	}

	test("Formats other than Dolby Vision are unchanged") {
		val hevc = createFormat(MimeTypes.VIDEO_H265, "hvc1.2.4.L153.B0", hevcParameterSets)
		val av1 = createFormat(MimeTypes.VIDEO_AV1, "av01.0.12M.10", av1Configuration)

		hevc.withPlayableDolbyVision(DolbyVisionProfile7Support.BASE_LAYER) shouldBeSameInstanceAs hevc
		av1.withPlayableDolbyVision(DolbyVisionProfile7Support.BASE_LAYER) shouldBeSameInstanceAs av1
		hevc.isHevcDolbyVision shouldBe false
		av1.isAv1DolbyVision shouldBe false
	}
})
