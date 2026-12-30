package ru.hgd.sdlc.adapters.plugin.agent.profile;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.regex.Pattern;

/** Gateway IDs keep their original spelling. ACP variants are only interpreted at the CLI boundary. */
public record AgentModelCatalog(List<String> ids, String initialModel) {
    private static final Logger log = LoggerFactory.getLogger(AgentModelCatalog.class);
    private static final Pattern CODEX_ID = Pattern.compile("([^\\[\\]]+)\\[(?:none|minimal|low|medium|high|xhigh)]");

    public AgentModelCatalog {
        ids = List.copyOf(ids);
        if (!ids.contains(initialModel)) throw new IllegalArgumentException("AGENT_CATALOG_INVALID");
    }

    static boolean validId(String agent, String id) {
        if (id.chars().anyMatch(Character::isISOControl)) return false;
        return !"codex".equals(agent) || (!id.contains("[") && !id.contains("]"));
    }

    static AgentModelCatalog select(List<String> entries, String preferred) {
        var ids = entries.stream().filter(id -> !id.isBlank()).distinct().toList();
        if (ids.isEmpty()) throw new IllegalArgumentException("AGENT_CATALOG_EMPTY");
        if (ids.contains(preferred)) return new AgentModelCatalog(ids, preferred);
        var matches = ids.stream().filter(preferred::equalsIgnoreCase).toList();
        if (matches.size() > 1) throw new IllegalArgumentException("AGENT_CATALOG_AMBIGUOUS");
        if (matches.isEmpty()) {
            log.warn("Gateway catalog omits the configured model, starting with the first available model");
            return new AgentModelCatalog(ids, ids.getFirst());
        }
        return new AgentModelCatalog(ids, matches.getFirst());
    }

    public String providerId(String agent, String acpId) {
        if (acpId == null) return null;
        String id = acpId;
        if ("codex".equals(agent) && !ids.contains(acpId)) {
            var match = CODEX_ID.matcher(acpId);
            if (!match.matches()) return null;
            id = match.group(1);
        } else if (("qwen".equals(agent) || "gigacode".equals(agent)) && acpId.endsWith("(anthropic)")) {
            id = acpId.substring(0, acpId.length() - "(anthropic)".length());
        }
        return ids.contains(id) ? id : null;
    }
}
