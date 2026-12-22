"""Check public replacement restore cases in a separately authenticated publisher iOS JUnit artifact."""
import hashlib
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

REQUIRED = {
    "CoinControlTest": ["peerFlushCannotCommitFailedUnfreezeOnRestart", "interruptedUnfreezePreservesBothListsAndRejectsCorruptRecovery"],
    "ArkExportTest": ["unreadableDatabaseAborts", "unreadableConfigurationAborts", "presentButUnreadableWalAborts", "missingDatabaseWithKnownWordsAborts", "absentWalIsOptional", "unrelatedWalletIsNotIncluded", "absentArkIsOptional", "existingArkWithUnavailableSecretAborts", "enabledArkWithNoReadableStateAborts", "matchingAndDerivedWalletsKeepTheirJournal", "emptyRequiredDatabaseAborts"],
    "ArkFileWriterTest": ["reportsRejectedConfigAndDatabaseWrites"],
    "WalletModelTest": [
        "delayedDiscoveryCannotPublishIntoAnotherWalletOrAfterReturn",
        "disabledDiscoveryRejectsOutstandingAndNewRequests",

        "pendingChangedBeforeRetryAfterUpgrade",
        "pendingChangedWhileRetryQueuedAfterUpgrade",
        "pendingCorruptAfterUpgradeKeepsDeletionGuard",
        "pendingIsolationAfterUpgradeAndWalletSwitch",
        "pendingLostReceiptThenSuccessfulRetryAfterSwitch",
        "pendingReplacementDuringAcknowledgementSurvives",
        "pendingRetryAfterSwitchRejectsUnavailableStorage",
        "journalFlushFailurePreventsBroadcastAndRetry",
        "journalDroppedWritePreventsBroadcastAndRetry",
        "journalDroppedChangePreventsBroadcast",
        "lostBroadcastReceiptRestoresAndResendsOnlyTheOriginalTransaction",
        "openingArkDuringCreateDoesNotMisclassifyItsSavedWords",
        "arkActivationKeepsExistingDatabaseWhenWordsUnavailable",
        "recoveryBackupRequiresTheSelectedWalletAndCompleteLocalFiles",
        "damagedChannelBackupKeepsPreviouslyStagedRecovery",
        "encryptedReexportKeepsUnconsumedChannelRecoveryAfterRestart",
        "restoreLightningWhenBackupOmitsDisplaySettings",
        "version04UpgradePreservesPublishedWalletCatalogKeysAndPolicies",
        "separateHotWalletsKeepSecretsNamesAddressesAndSelectionAcrossRestart",
        "pendingPaymentBelongsToItsWalletAndBlocksOnlyThatWalletsRemoval",
        "frozenReviewCannotPromptUnlockAndStorageChangesCannotSlipPastUnlock",
    ],
    "EngineIsolationTest": [
        "twoWalletsCannotReadOrEraseEachOthersChannelRestore",
        "liveNativeEngineCannotBeReboundByASecondWalletOrBackgroundWorker",
    ],
}

def check(path, expected):
    with open(path, "rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
            raise ValueError("reports ZIP digest mismatch")
        with zipfile.ZipFile(stream) as archive:
            for suite, names in REQUIRED.items():
                classname = "com.kilombino.kilowallet.app." + suite
                member = "app/build/test-results/iosX64Test/TEST-" + classname + ".xml"
                entries = [i for i in archive.infolist() if i.filename == member]
                if len(entries) != 1 or entries[0].file_size > 4_000_000:
                    raise ValueError("missing, ambiguous, or oversized native suite: " + suite)
                root = ET.fromstring(archive.read(entries[0]))
                if root.tag != "testsuite" or any(root.get(k) != "0" for k in ("failures", "errors")):
                    raise ValueError("native suite did not pass: " + suite)
                for name in names:
                    case = [x for x in root.findall("testcase") if x.get("classname") == classname and x.get("name") == name + "[iosX64]"]
                    if len(case) != 1 or any(case[0].find(k) is not None for k in ("skipped", "error", "failure")):
                        raise ValueError("native case absent, ambiguous, or not passed: " + name)
    return sum(map(len, REQUIRED.values()))

if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("usage: python3 check-native-cases.py REPORTS.zip GITHUB_SHA256_HEX")
    print(f"{check(Path(sys.argv[1]), sys.argv[2])} required iOS simulator cases passed")
