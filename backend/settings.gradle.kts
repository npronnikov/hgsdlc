rootProject.name = "human-guided-sdlc"
include(":database-schema", ":core", ":api", ":worker", ":standalone", ":event-stream", ":modules:scheduling", ":modules:scheduling:receiver", ":shared-kernel", ":modules:identity", ":modules:projects", ":modules:integrations", ":modules:catalog", ":modules:catalog:authoring")
include(":modules:notifications-api", ":modules:notifications", ":modules:analytics-api", ":modules:analytics", ":modules:analytics-metrics")
include(":modules:evaluation")
include(":modules:assistant")
include(":modules:orchestration:execution")
include(":modules:configuration", ":modules:orchestration-api", ":modules:orchestration")
include(":modules:http-streaming")
include(":modules:runtime-settings")
