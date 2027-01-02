# Samsung compatibility

Check the [support table](../../README.md) for user-facing status. For a new APK, first identify the package that owns the failing operation. The OS version alone cannot identify a ported provider.

1. Match the APK hash against the [test corpus](../../scripts/shims/corpus.json). Record the editor and provider separately, including whether the provider is AOD or Clock Style.
2. Follow the [shim architecture](SHIM_ARCHITECTURE.md) and [binding map](SHIMS.md). Resolve ambiguous members by inspecting their callers and field types. Keep unsupported features isolated.
3. Run the [shim checks](../../scripts/shims/check.ps1) and the [APK audit](../../scripts/apk-audit/run.ps1). Check skipped inputs before reporting coverage. Regenerate the [literal lookup inventory](reflection-inventory.json) with `python scripts/compatibility-inventory.py` when reflection sites move.
4. Use [Android probes](ANDROID_PROBES.md) and verify the actual editor, Apply, reopen, wake and AOD paths on the target device. See [device coverage](../VALIDATION.md).

## Version-specific contracts

| Target | References |
| --- | --- |
| One UI 8.0 | [Early editor and provider](ONE_UI_8_0.md) |
| One UI 8.5 | [Dressroom 2.9.60.51](DRESSROOM_2.9.60.51.md), [AOD 8.9.32.95](AOD_8.9.32.95.md), [AOD 8.9.36.23](AOD_8.9.36.23.md), [SystemUI 4006](SYSTEMUI_16_4006.md), [earlier APK pair](Dressroom-2.9.50.90-AOD-8.9.28.18.md) |
| Foldables | [One UI 9](ONE_UI_9_FOLDABLES.md), [Fold8 editor](FOLD8_3.0.01.20.md), [screen profiles](FOLD8_SCREEN_PROFILES.md), [parity checks](FOLDABLE_PARITY.md) |
| One UI 9.5 | [Beta binding changes](ONE_UI_9_5_BETA.md) |

On 8.5, skipped saves also invoke the completion listener. Freeze a separate settings snapshot for each save coroutine. Commit only after its normal return and discard on failure. Confirm persistence by reopening the editor and reading back the provider state.
