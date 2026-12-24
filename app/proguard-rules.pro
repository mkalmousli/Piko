# Piko keeps its surface small; default R8 rules are sufficient.
-keepattributes *Annotation*
# Shorter class names and package-private access shrink the dex further.
-repackageclasses ''
-allowaccessmodification
