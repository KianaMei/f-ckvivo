# Vivo Power Insight uses org.json directly (no reflection serialization).
# Keep Android entry points cleanly.
-keep class dev.ganvivo.powerinsight.MainActivity { *; }
-keep class dev.ganvivo.powerinsight.boost.ChargeBoostService { *; }
-keep class dev.ganvivo.powerinsight.data.FoldRelayJobService { *; }
