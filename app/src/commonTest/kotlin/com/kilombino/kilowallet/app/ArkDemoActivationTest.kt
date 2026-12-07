package com.kilombino.kilowallet.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ArkDemoActivationTest {
    @Test fun creationErrorOnIntroEndsTheWait() {
        assertNull(arkDemoActivationReady(ArkModel.View.Intro, null))
        assertEquals(false, arkDemoActivationReady(ArkModel.View.Intro, "Error: synthetic gateway timeout"))
    }

    @Test fun engineFailureNeverStartsBackup() {
        assertEquals(false, arkDemoActivationReady(ArkModel.View.Failed("fixture"), null))
        assertNull(arkDemoActivationReady(ArkModel.View.Starting, null))
        assertEquals(false, arkDemoActivationReady(ArkModel.View.RecoveryNeeded, null))
    }

    @Test fun onlyReadyStartsBackup() {
        assertNull(arkDemoActivationReady(ArkModel.View.Intro, "fixture informational message"))
        assertEquals(true, arkDemoActivationReady(ArkModel.View.Ready, null))
    }
}
