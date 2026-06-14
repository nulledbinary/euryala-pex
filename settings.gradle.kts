rootProject.name = "euryaluspex"

// Euryalus core lives next door. As a composite build, its `gg.euryalus:euryalus`
// dependency below is substituted by the local project automatically.
includeBuild("../euryalus")
