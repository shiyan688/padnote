#!/usr/bin/env bash
set -euo pipefail
adb install -r artifacts/android/padnote-beta.apk
adb install -r artifacts/android/tablet-tests.apk
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
classes="com.padnote.android.DshSelectionHandoffInstrumentedTest#lassoCanSendSelectionToPairedDshWithoutAnyTabletAiProfile,com.padnote.android.AgentTaskStoreInstrumentedTest#selectionImageBundleRequiresCapabilityAndPersistsOnlyTheCropBundle,com.padnote.android.AgentImageToPaperInstrumentedTest#cancelPreviewLeavesPaperUntouchedThenConfirmedImageReopensOnce,com.padnote.android.AgentImageToPaperInstrumentedTest#sourceNoteResultsButtonOpensImagePreviewDirectly,com.padnote.android.FunctionPlotInstrumentedTest#toolbarInsertReopenEditAndPersistFunctionPlot,com.padnote.android.PdfExportTest#flattenedPdfDrawsLocallyPlottedFunctionWithAdaptiveYRange"
adb shell am instrument -w -e class "$classes" com.padnote.android.beta.test/androidx.test.runner.AndroidJUnitRunner | tee "$RUNNER_TEMP/tablet-test-results.txt"
grep -Eq '^OK \(6 tests\)' "$RUNNER_TEMP/tablet-test-results.txt"
