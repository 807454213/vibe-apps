package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class PersonalProfileTest {
    @Test fun allFieldsAreOptionalAndWhitespaceIsNotAProfile() {
        assertFalse(PersonalProfile().hasContent)
        assertFalse(PersonalProfile("  ", "\n").normalized().hasContent)
    }
    @Test fun normalizedProfilePreservesUserMeaningAndMultilineText() {
        val profile = PersonalProfile("  小林  ", " 学生\r\n爱阅读 ", "慢热🙂", " 简短自然 ", "不替我承诺")
        assertEquals(PersonalProfile("小林", "学生\n爱阅读", "慢热🙂", "简短自然", "不替我承诺"), profile.normalized())
    }
    @Test fun jsonRoundTripPreservesQuotesEmojiAndNewlines() {
        val profile = PersonalProfile("小林", "喜欢\"阅读\"\n和运动", "慢热🙂", "简短", "不承诺时间")
        assertEquals(profile, PersonalProfile.fromJson(profile.toJson()))
        assertEquals(PersonalProfile(), PersonalProfile.fromJson("{}"))
    }
    @Test fun everyFieldHasAnIndependentBoundAndControlCharactersAreRejected() {
        val valid = PersonalProfile("字".repeat(40), "字".repeat(240), "字".repeat(240), "字".repeat(240), "字".repeat(240))
        assertEquals(valid, valid.normalized())
        for (invalid in listOf(valid.copy(nickname = "字".repeat(41)), valid.copy(background = "字".repeat(241)),
                valid.copy(personality = "字".repeat(241)), valid.copy(style = "字".repeat(241)),
                valid.copy(boundaries = "字".repeat(241)), valid.copy(nickname = "小\u0000林"))) {
            try { invalid.normalized(); fail("Expected rejected profile") }
            catch (failure: ReplyFailure) { assertEquals(FailureKind.PROFILE, failure.kind) }
        }
    }
    @Test fun malformedOrNonStringStoredFieldsDoNotBecomeBackgroundText() {
        for (value in listOf("not json", "{\"nickname\":12}", "{\"background\":{\"secret\":\"x\"}}")) {
            try { PersonalProfile.fromJson(value); fail("Expected rejected profile") }
            catch (failure: ReplyFailure) { assertEquals(FailureKind.PROFILE, failure.kind) }
        }
    }
}
