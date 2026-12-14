package app.blockwork.domain.update

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AppVersionTest {
    @Test fun parsesTagsAndVersionNames() {
        assertThat(AppVersion.parse("v1.2.3")).isEqualTo(AppVersion(1, 2, 3))
        assertThat(AppVersion.parse("0.8.2")).isEqualTo(AppVersion(0, 8, 2))
        assertThat(AppVersion.parse(" 0.8.2-debug ")).isEqualTo(AppVersion(0, 8, 2))
        assertThat(AppVersion.parse("0.0.0-dev")).isEqualTo(AppVersion(0, 0, 0))
    }

    @Test fun rejectsOtherText() {
        listOf("", "v1.2", "1.2.3.4", "latest", "v1.x.3", "1.2.3beta").forEach {
            assertThat(AppVersion.parse(it)).isNull()
        }
    }

    @Test fun comparesNumericallyNotAlphabetically() {
        assertThat(AppVersion(0, 10, 0)).isGreaterThan(AppVersion(0, 9, 9))
        assertThat(AppVersion(1, 0, 0)).isGreaterThan(AppVersion(0, 99, 99))
        assertThat(AppVersion(0, 8, 10)).isGreaterThan(AppVersion(0, 8, 2))
    }

    @Test fun detectsUpdates() {
        assertThat(AppVersion.isUpdate("0.8.2", "v0.9.0")).isTrue()
        assertThat(AppVersion.isUpdate("0.8.2", "v0.8.2")).isFalse()
        assertThat(AppVersion.isUpdate("0.9.0", "v0.8.2")).isFalse()
        assertThat(AppVersion.isUpdate("0.8.2-debug", "v0.8.3")).isTrue()
    }

    @Test fun developmentBuildsAreOlderAndBadTagsNeverNewer() {
        assertThat(AppVersion.isUpdate("0.0.0-dev", "v0.0.1")).isTrue()
        assertThat(AppVersion.isUpdate("something", "v0.1.0")).isTrue()
        assertThat(AppVersion.isUpdate("0.8.2", "nightly")).isFalse()
    }
}
