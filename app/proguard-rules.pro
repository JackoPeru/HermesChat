# HermesChat — R8 rules. Nessuna regola custom necessaria: l'app usa
# kotlinx-serialization i cui consumer rules arrivano dai suoi AAR (>=1.4), e i
# serializer sono generati dal plugin, non via reflection. (Il file precedente
# era copiato da Hermes Studio: teneva per intero com.hermes.studio.** + Moshi,
# che qui non esiste.)
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
