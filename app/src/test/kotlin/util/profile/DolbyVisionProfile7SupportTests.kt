package org.jellyfin.androidtv.util.profile

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.jellyfin.playback.media3.exoplayer.video.DolbyVisionProfile7Support

class DolbyVisionProfile7SupportTests : FunSpec({
	beforeEach {
		mockkObject(KnownDefects)
	}

	afterEach {
		unmockkObject(KnownDefects)
	}

	fun getSupport(
		dolbyVision: Boolean,
		profile8: Boolean = dolbyVision,
		enhancementLayer: Boolean = false,
		unreportedProfile7: Boolean = false,
	): DolbyVisionProfile7Support {
		every { KnownDefects.unreportedDoviProfile7Support } returns unreportedProfile7
		return mockk<MediaCodecCapabilitiesTest> {
			every { supportsHevcDolbyVision() } returns dolbyVision
			every { supportsHevcDolbyVisionProfile8() } returns profile8
			every { supportsHevcDolbyVisionEL() } returns enhancementLayer
			every { getDolbyVisionProfile7Support() } answers { callOriginal() }
		}.getDolbyVisionProfile7Support()
	}

	test("Profile 7 is native with an enhancement layer decoder") {
		getSupport(dolbyVision = true, enhancementLayer = true) shouldBe DolbyVisionProfile7Support.NATIVE
	}

	test("Unreported profile 7 support needs a Dolby Vision decoder") {
		// The model name is the same for all SHIELD devices, only the newest has Dolby Vision
		getSupport(dolbyVision = true, unreportedProfile7 = true) shouldBe DolbyVisionProfile7Support.NATIVE
		getSupport(dolbyVision = false, unreportedProfile7 = true) shouldBe DolbyVisionProfile7Support.BASE_LAYER
	}

	test("Profile 7 is converted with a profile 8 decoder") {
		getSupport(dolbyVision = true) shouldBe DolbyVisionProfile7Support.CONVERT_TO_PROFILE_8
	}

	test("Only the base layer is played without a profile 8 decoder") {
		getSupport(dolbyVision = true, profile8 = false) shouldBe DolbyVisionProfile7Support.BASE_LAYER
		getSupport(dolbyVision = false) shouldBe DolbyVisionProfile7Support.BASE_LAYER
	}
})
