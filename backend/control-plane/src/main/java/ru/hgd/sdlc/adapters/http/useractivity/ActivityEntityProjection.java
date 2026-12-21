package ru.hgd.sdlc.adapters.http.useractivity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.shared.secret.SecretUnavailableException;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectLaunchProfileRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectPublicationTemplatesRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectLaunchProfileEntity;
import ru.hgd.sdlc.domain.project.ProjectPublicationTemplates;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Поля сущности, по которым журнал действий показывает «было — стало». В проекцию попадают
 * идентификаторы и параметры настройки, а не содержимое: у правил проекта — только размер,
 * у вебхука — факт наличия токена, у сервера MCP — конфигурация, в которой секреты уже
 * заменены видом значения (заголовки и переменные окружения — полями с их именами, аргументы
 * команды — числом, адрес — местом назначения); у провайдера хранилища исходников и ключа API —
 * параметры без секрета.
 * Значения проходят общую маскировку деталей при записи события.
 * <p>
 * Записи состояния с префиксом {@link #COMPARE_PREFIX} в журнал не попадают: они нужны, чтобы
 * заметить замену того, что журнал не хранит (токен, текст запроса), и назвать это фактом.
 */
@Component
public class ActivityEntityProjection {

    private static final TypeReference<LinkedHashMap<String, Object>> JSON_OBJECT = new TypeReference<>() {
    };
    /**
     * {@code _compare.<факт>} — значение только для сравнения «было — стало»: его смена пишется как
     * {@code <факт>: true}. Так замечают замену того, что журнал не показывает, — иначе она была бы
     * неотличима от сохранения без изменения.
     */
    public static final String COMPARE_PREFIX = "_compare.";
    /** Имя поля состояния, из которого берётся деловое название сущности. */
    private static final Map<String, String> TITLE_FIELDS = Map.ofEntries(
            Map.entry("project", "name"), Map.entry("launch_profile", "name"), Map.entry("mcp_server", "canonical_name"),
            Map.entry("outbound_webhook", "display_name"), Map.entry("team", "name"), Map.entry("scm_provider", "name"),
            Map.entry("api_key", "name"), Map.entry("run_schedule", "flow_canonical_name"),
            Map.entry("flow", "name"), Map.entry("skill", "name"), Map.entry("subagent", "name"));
    /** Публичные суффиксы из двух меток, за которыми домен регистрируется на третьем уровне. */
    private static final Set<String> SECOND_LEVEL_SUFFIXES = Set.of(
            "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk", "ltd.uk", "plc.uk",
            "com.au", "net.au", "org.au", "edu.au", "gov.au", "asn.au", "id.au",
            "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp", "co.kr", "or.kr", "ne.kr", "re.kr",
            "com.br", "net.br", "org.br", "gov.br", "com.cn", "net.cn", "org.cn", "gov.cn",
            "co.in", "net.in", "org.in", "firm.in", "gen.in", "co.nz", "net.nz", "org.nz", "ac.nz",
            "co.za", "net.za", "org.za", "web.za", "com.tw", "org.tw", "net.tw", "com.hk", "org.hk",
            "com.sg", "net.sg", "org.sg", "com.mx", "org.mx", "net.mx", "com.ar", "net.ar", "org.ar",
            "com.tr", "net.tr", "org.tr", "com.ua", "net.ua", "org.ua", "co.il", "org.il", "net.il", "ac.il",
            "co.id", "or.id", "web.id", "ac.id", "co.th", "in.th", "or.th", "co.ke", "com.ng", "com.vn",
            "com.pk", "com.bd", "com.eg", "com.sa", "com.ae", "com.my", "net.my", "org.my", "com.es",
            "com.pt", "com.pl", "com.ru", "net.ru", "org.ru");

    private final ProjectRepository projects;
    private final ProjectLaunchProfileRepository launchProfiles;
    private final McpServerSettingsRepository mcpServers;
    private final WebhookRepository webhooks;
    private final TeamRepository teams;
    private final ExecutionRunScheduleRepository schedules;
    private final ProjectRepositoryRefRepository projectRepositories;
    private final ProjectPublicationTemplatesRepository publicationTemplates;
    private final ScmProviderConfigRepository scmProviders;
    private final ApiKeyRepository apiKeys;
    private final WorkflowRepository workflows;
    private final SkillRepository skills;
    private final SubagentRepository subagents;
    private final ObjectMapper objectMapper;
    /** Хранилище секретов: значение ключа журнал сравнивает отпечатком, ни значение, ни ссылка в журнал не попадают. */
    private final SecretStorePort secretStore;

    public ActivityEntityProjection(ProjectRepository projects,
                                    ProjectLaunchProfileRepository launchProfiles,
                                    McpServerSettingsRepository mcpServers,
                                    WebhookRepository webhooks,
                                    TeamRepository teams,
                                    ExecutionRunScheduleRepository schedules,
                                    ProjectRepositoryRefRepository projectRepositories,
                                    ProjectPublicationTemplatesRepository publicationTemplates,
                                    ScmProviderConfigRepository scmProviders,
                                    ApiKeyRepository apiKeys,
                                    WorkflowRepository workflows,
                                    SkillRepository skills,
                                    SubagentRepository subagents,
                                    ObjectMapper objectMapper,
                                    Optional<SecretStorePort> secretStore) {
        this.projects = projects;
        this.launchProfiles = launchProfiles;
        this.mcpServers = mcpServers;
        this.webhooks = webhooks;
        this.teams = teams;
        this.schedules = schedules;
        this.projectRepositories = projectRepositories;
        this.publicationTemplates = publicationTemplates;
        this.scmProviders = scmProviders;
        this.apiKeys = apiKeys;
        this.workflows = workflows;
        this.skills = skills;
        this.subagents = subagents;
        this.secretStore = secretStore.orElse(null);
        this.objectMapper = objectMapper;
    }

    /**
     * Версия записи каталога, пока она есть: название, версия и статус — без YAML и файлов.
     * {@code kind} — {@code flow}, {@code skill} или {@code subagent}.
     */
    public Optional<Map<String, Object>> readCatalogueVersion(String kind, String entryId, String version) {
        if (entryId == null || version == null) {
            return Optional.empty();
        }
        return switch (kind == null ? "" : kind) {
            case "flow" -> workflows.findFirstByFlowIdAndVersionOrderBySavedAtDesc(entryId, version)
                    .map(found -> catalogueVersion(found.getTitle(), found.getVersion(), found.getStatus()));
            case "skill" -> skills.findFirstBySkillIdAndVersionOrderBySavedAtDesc(entryId, version)
                    .map(found -> catalogueVersion(found.getName(), found.getVersion(), found.getStatus()));
            case "subagent" -> subagents.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(entryId, version)
                    .map(found -> catalogueVersion(found.getName(), found.getVersion(), found.getStatus()));
            default -> Optional.empty();
        };
    }

    private static Map<String, Object> catalogueVersion(String name, String version, Enum<?> status) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", name);
        state.put("version", version);
        state.put("status", String.valueOf(status));
        return state;
    }

    /** Идентификатор профиля запуска по проекту и имени либо null, если профиля с таким именем нет. */
    public String launchProfileId(UUID projectId, String name) {
        return launchProfiles.findByProjectIdAndName(projectId, name)
                .map(profile -> profile.getId().toString()).orElse(null);
    }

    /** Вид записи каталога: {@code flow}, {@code skill} или {@code subagent}. */
    public static boolean catalogueEntry(String entityType) {
        return "flow".equals(entityType) || "skill".equals(entityType) || "subagent".equals(entityType);
    }

    /**
     * Последняя версия записи каталога — то, что меняют сохранение и смена жизненного цикла:
     * параметры записи без содержимого; содержимое — только отпечатком для факта изменения.
     */
    public Optional<Map<String, Object>> readCatalogueEntry(String entityType, String entryId) {
        if (entryId == null || entryId.isBlank()) {
            return Optional.empty();
        }
        return switch (entityType) {
            case "flow" -> workflows.findByFlowIdOrderBySavedAtDesc(entryId).stream().findFirst().map(this::ofFlow);
            case "skill" -> skills.findBySkillIdOrderBySavedAtDesc(entryId).stream().findFirst().map(this::ofSkill);
            case "subagent" -> subagents.findBySubagentIdOrderBySavedAtDesc(entryId).stream().findFirst()
                    .map(this::ofSubagent);
            default -> Optional.empty();
        };
    }

    private static String named(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private Map<String, Object> ofFlow(FlowVersion flow) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", flow.getTitle());
        state.put("version", flow.getVersion());
        state.put("status", named(flow.getStatus()));
        state.put("lifecycle_status", named(flow.getLifecycleStatus()));
        state.put("flow_kind", flow.getFlowKind());
        state.put("risk_level", flow.getRiskLevel());
        state.put("scope", flow.getScope());
        state.put("team_code", flow.getTeamCode());
        state.put("publication_status", named(flow.getPublicationStatus()));
        watch(state, "content_changed", flow.getFlowYaml());
        return state;
    }

    private Map<String, Object> ofSkill(SkillVersion skill) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", skill.getName());
        state.put("version", skill.getVersion());
        state.put("status", named(skill.getStatus()));
        state.put("lifecycle_status", named(skill.getLifecycleStatus()));
        state.put("skill_kind", skill.getSkillKind());
        state.put("scope", skill.getScope());
        state.put("team_code", skill.getTeamCode());
        state.put("publication_status", named(skill.getPublicationStatus()));
        watch(state, "content_changed", skill.getSkillMarkdown());
        return state;
    }

    private Map<String, Object> ofSubagent(SubagentVersion subagent) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", subagent.getName());
        state.put("version", subagent.getVersion());
        state.put("status", named(subagent.getStatus()));
        state.put("lifecycle_status", named(subagent.getLifecycleStatus()));
        state.put("scope", subagent.getScope());
        state.put("team_code", subagent.getTeamCode());
        state.put("publication_status", named(subagent.getPublicationStatus()));
        watch(state, "content_changed", subagent.getDefinitionContent());
        return state;
    }

    /** Есть ли у типа проекция: если нет, запрос не читает лишнего из базы. */
    public boolean tracked(String entityType) {
        return entityType != null && switch (entityType) {
            case "project", "launch_profile", "mcp_server", "outbound_webhook", "team", "run_schedule",
                 "scm_provider", "api_key" -> true;
            default -> false;
        };
    }

    /** Значение, которого в журнале нет: хранится отпечатком, чтобы замена не сошла за «без изменений». */
    private static void watch(Map<String, Object> state, String fact, String value) {
        state.put(COMPARE_PREFIX + fact, ChecksumUtil.sha256(value));
    }

    /** Поле состояния, в котором лежит деловое название сущности; null — у типа нет названия в проекции. */
    public static String titleField(String entityType) {
        return entityType == null ? null : TITLE_FIELDS.get(entityType);
    }

    /** Деловое название сущности по её состоянию — то, что видит журнал; null, если состояния или названия нет. */
    public static String titleOf(String entityType, Map<String, Object> state) {
        String field = titleField(entityType);
        Object title = field == null || state == null ? null : state.get(field);
        return title instanceof String text && !text.isBlank() ? text : null;
    }

    /** Состояние сущности сейчас; пусто, если сущность удалена или тип не отслеживается. */
    public Optional<Map<String, Object>> read(String entityType, UUID id, UUID projectId) {
        if (!tracked(entityType) || id == null) {
            return Optional.empty();
        }
        return switch (entityType) {
            case "project" -> projects.findById(id).map(this::ofProject);
            case "launch_profile" -> launchProfiles.findByIdAndProjectId(id, projectId).map(this::ofLaunchProfile);
            case "mcp_server" -> mcpServers.findById(id).map(this::ofMcpServer);
            case "outbound_webhook" -> webhooks.findOutboundHookById(id).map(this::ofWebhook);
            case "team" -> teams.findById(id).map(this::ofTeam);
            case "scm_provider" -> scmProviders.findById(id).map(this::ofScmProvider);
            case "api_key" -> apiKeys.findById(id).map(this::ofApiKey);
            default -> schedules.findById(id).map(this::ofSchedule);
        };
    }

    private Map<String, Object> ofProject(Project project) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", project.getName());
        state.put("description", project.getDescription());
        state.put("team_id", project.getTeamId());
        state.put("scm_provider_id", project.getScmProviderId());
        state.put("status", String.valueOf(project.getStatus()));
        state.put("gate_commit_identity_mode", String.valueOf(project.getGateCommitIdentityMode()));
        state.put("outbound_webhooks_enabled", project.isOutboundWebhooksEnabled());
        String rules = project.getRulesBootstrapMarkdown();
        state.put("rules_bootstrap_markdown_chars", rules == null ? 0 : rules.length());
        watch(state, "rules_changed", rules);
        // адрес и ветка — скалярами: вложенный объект в разнице полей обрезается маскировкой
        for (ProjectRepositoryEntity repository
                : projectRepositories.findByProjectIdOrderByAliasAsc(project.getId())) {
            state.put("repository_url." + repository.getAlias(), repository.getRepoUrl());
            state.put("repository_branch." + repository.getAlias(), repository.getDefaultBranch());
        }
        publicationTemplates.findByProjectId(project.getId()).ifPresent(templates -> {
            putTemplateChars(state, "publish_commit_message", templates.getPublishCommitMessage());
            putTemplateChars(state, "publish_pr_title", templates.getPublishPrTitle());
            putTemplateChars(state, "publish_pr_body", templates.getPublishPrBody());
            putTemplateChars(state, "human_approval_commit_message", templates.getHumanApprovalCommitMessage());
            putTemplateChars(state, "takeover_snapshot_commit_message", templates.getTakeoverSnapshotCommitMessage());
            putTemplateChars(state, "failure_snapshot_commit_message", templates.getFailureSnapshotCommitMessage());
        });
        return state;
    }

    private static void putTemplateChars(Map<String, Object> state, String name, String template) {
        state.put("publication_template." + name + "_chars", template == null ? null : template.length());
        watch(state, "publication_template." + name + "_changed", template);
    }

    private Map<String, Object> ofLaunchProfile(ProjectLaunchProfileEntity profile) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", profile.getName());
        state.put("flow_canonical_name", profile.getFlowCanonicalName());
        state.put("flow_repository_alias", profile.getFlowRepositoryAlias());
        state.put("publish_mode", profile.getPublishMode());
        state.put("gate_mode", profile.getGateMode());
        state.put("external_gate_bindings", bindings(profile.getExternalGateBindingsJson()));
        // сами привязки (адаптер и маршрут) — не показываются, но их замена должна быть видна
        watch(state, "external_gate_bindings_changed", profile.getExternalGateBindingsJson());
        state.put("shared_with_product_owner", profile.isSharedWithProductOwner());
        state.put("product_owner_repository_alias", profile.getProductOwnerRepositoryAlias());
        return state;
    }

    private Map<String, Object> ofMcpServer(McpServerSettingEntity server) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("canonical_name", server.getCanonicalName());
        state.put("description", server.getDescription());
        state.put("enabled", server.isEnabled());
        state.put("transport", String.valueOf(server.getTransport()));
        state.put("project_id", server.getProjectId());
        // ссылка на секрет журналу ничего не говорит: важно лишь, что секретное значение заменено
        List<String> references = new ArrayList<>();
        for (Map.Entry<String, Object> entry : jsonObject(server.getConfigJson()).entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if ("connection".equals(key) && value instanceof Map<?, ?> connection) {
                state.put("config.connection", connectionState(connection, state, references));
            } else if (("headers".equals(key) || "environment".equals(key)) && value instanceof List<?> entries) {
                state.put("config." + key, namedValues(entries, references));
            } else {
                state.put("config." + key, withoutSecretReferences(value, references));
            }
        }
        if (!references.isEmpty()) {
            watch(state, "key_replaced", String.join("\n", references.stream().sorted().toList()));
        }
        return state;
    }

    /**
     * Соединение сервера. Аргументы команды — содержимое (в них бывает токен): журнал хранит их число
     * и факт изменения. Адрес — место назначения, как у вебхука: токен бывает и в пути, и в нестандартном
     * параметре запроса, поэтому открыты схема и хост, путь — длиной, запрос — фактом наличия.
     */
    private static Map<String, Object> connectionState(Map<?, ?> connection, Map<String, Object> state,
                                                        List<String> references) {
        Map<String, Object> connectionState = new LinkedHashMap<>();
        for (Map.Entry<?, ?> field : connection.entrySet()) {
            String name = String.valueOf(field.getKey());
            Object item = field.getValue();
            if ("args".equals(name) && item instanceof List<?> args) {
                connectionState.put("args_number", args.size());
                watch(state, "args_changed", String.join("\n", args.stream().map(String::valueOf).toList()));
            } else if ("url".equals(name)) {
                String url = item instanceof String text ? text : null;
                connectionState.putAll(urlDestination(url));
                watch(state, "url_changed", url);
            } else {
                connectionState.put(name, withoutSecretReferences(item, references));
            }
        }
        return connectionState;
    }

    /**
     * Список «имя — значение» ({@code headers}, {@code environment}) — записями с именем элемента:
     * так значение маскируется по имени ({@code X-Api-Key}, {@code DB_PASSWORD}), а в списке оно шло
     * под нейтральным ключом {@code value} открытым текстом.
     */
    private static Map<String, Object> namedValues(List<?> entries, List<String> references) {
        Map<String, Object> values = new LinkedHashMap<>();
        Map<String, Integer> repeats = new HashMap<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> item)) {
                continue;
            }
            String name = String.valueOf(item.get("name"));
            // повтор имени — с порядковым номером: иначе один элемент списка скрыл бы другой
            int repeat = repeats.merge(name, 1, Integer::sum);
            values.put(repeat == 1 ? name : name + "#" + repeat, withoutSecretReferences(item.get("value"), references));
        }
        return values;
    }

    /** Копия значения без {@code secret_id}; встреченные ссылки собираются в {@code references}. */
    private static Object withoutSecretReferences(Object value, List<String> references) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if ("secret_id".equals(String.valueOf(entry.getKey()))) {
                    references.add(String.valueOf(entry.getValue()));
                } else {
                    copy.put(String.valueOf(entry.getKey()), withoutSecretReferences(entry.getValue(), references));
                }
            }
            return copy;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(item -> withoutSecretReferences(item, references)).toList();
        }
        return value;
    }

    private Map<String, Object> ofWebhook(OutboundHookEntity hook) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", hook.getName());
        state.put("display_name", hook.getDisplayName());
        // токен бывает в пути адреса и в нестандартном параметре запроса: адрес — только местом назначения
        putUrlDestination(state, hook.getUrl());
        state.put("method", hook.getMethod());
        state.put("event", String.valueOf(hook.getEvent()));
        state.put("header_name", hook.getHeaderName());
        // токен вебхука лежит в хранилище секретов, в строке — только ссылка на него: журнал хранит факт, что
        // секрет задан; замена узнаётся по отпечатку значения, ни значение, ни ссылка в журнал не попадают
        state.put("token_set", hook.getSecretRef() != null && !hook.getSecretRef().isBlank());
        watch(state, "key_replaced", secretFingerprint(hook.getSecretRef()));
        return state;
    }

    /** Схема и хост — открыто, путь — длиной, строка запроса — фактом наличия; смена адреса видна фактом. */
    private static void putUrlDestination(Map<String, Object> state, String url) {
        state.putAll(urlDestination(url));
        watch(state, "url_changed", url);
    }

    /** Место назначения адреса без самого адреса: токен бывает и в пути, и в нестандартном параметре запроса. */
    private static Map<String, Object> urlDestination(String url) {
        URI uri = null;
        try {
            uri = URI.create(url == null ? "" : url.trim());
        } catch (IllegalArgumentException notAnAddress) {
            // адрес, который не разобрать, не показывается вовсе
        }
        String scheme = uri == null ? null : uri.getScheme();
        String path = uri == null ? null : uri.getRawPath();
        Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("scheme", scheme == null ? null : scheme.toLowerCase(Locale.ROOT));
        destination.put("host", hostOf(uri));
        destination.put("path_chars", path == null ? 0 : path.length());
        destination.put("has_query", uri != null && uri.getRawQuery() != null && !uri.getRawQuery().isEmpty());
        return destination;
    }

    /**
     * Хост — регистрируемый домен без учётных данных пользователя. Поддомены в журнал не попадают:
     * в них бывает токен ({@code <токен>.webhook.example}). IP-адрес, {@code localhost} и имя,
     * которое не разобрать как хост, — как есть (Authority без учётных данных).
     */
    private static String hostOf(URI uri) {
        if (uri == null) {
            return null;
        }
        if (uri.getHost() != null) {
            return registrableDomain(uri.getHost().toLowerCase(Locale.ROOT));
        }
        String authority = uri.getRawAuthority();
        if (authority == null) {
            return null;
        }
        String host = authority.substring(authority.lastIndexOf('@') + 1);
        // порт и литерал IPv6 в квадратных скобках — не часть домена
        int port = host.startsWith("[") ? -1 : host.lastIndexOf(':');
        String domain = registrableDomain((port < 0 ? host : host.substring(0, port)).toLowerCase(Locale.ROOT));
        return port < 0 ? domain : domain + host.substring(port);
    }

    /**
     * Последние две метки домена, а для известных многочастных публичных суффиксов
     * ({@code co.uk}, {@code com.au}) — три: домен регистрируется на уровень ниже суффикса.
     */
    static String registrableDomain(String host) {
        String[] labels = host.split("\\.", -1);
        String top = labels[labels.length - 1];
        // одна метка (localhost), IP-адрес или адрес с точкой на конце
        if (labels.length <= 2 || host.contains(":") || top.isEmpty() || !Character.isLetter(top.charAt(0))) {
            return host;
        }
        String suffix = labels[labels.length - 2] + "." + labels[labels.length - 1];
        return labels.length >= 3 && SECOND_LEVEL_SUFFIXES.contains(suffix)
                ? labels[labels.length - 3] + "." + suffix : suffix;
    }


    private Map<String, Object> ofTeam(Team team) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", team.getName());
        state.put("status", String.valueOf(team.getStatus()));
        state.put("default_team", team.isDefaultTeam());
        return state;
    }

    /**
     * Значение ключа доступа журнал не хранит — только факт, что оно задано. Ключ лежит в хранилище секретов,
     * в домен приходит ссылка на него: повторное сохранение того же ключа даёт новую ссылку, поэтому
     * заменой считается только изменившееся значение.
     */
    private Map<String, Object> ofScmProvider(ScmProviderConfig provider) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", provider.getName());
        state.put("scm_provider", provider.getScmProvider());
        state.put("api_base_url", provider.getApiBaseUrl());
        state.put("username", provider.getUsername());
        state.put("key_set", provider.getSecretRef() != null && !provider.getSecretRef().isBlank());
        watch(state, "key_replaced", secretFingerprint(provider.getSecretRef()));
        return state;
    }

    /**
     * Отпечаток значения секрета по его ссылке. Хранилище недоступно или значения нет — отпечатком служит
     * ссылка: замена тогда видна по ссылке, а «без изменений» не подменяется ошибкой чтения.
     */
    private String secretFingerprint(String reference) {
        if (reference == null || reference.isBlank()) {
            return null;
        }
        if (secretStore == null) {
            return "reference:" + reference;
        }
        try {
            return ChecksumUtil.sha256(new String(secretStore.resolve(reference), StandardCharsets.UTF_8));
        } catch (SecretUnavailableException unavailable) {
            return "reference:" + reference;
        }
    }

    private Map<String, Object> ofApiKey(ApiKeyEntity apiKey) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", apiKey.getName());
        state.put("expires_at", String.valueOf(apiKey.getExpiresAt()));
        state.put("revoked", apiKey.getRevokedAt() != null);
        state.put("allowed_projects", apiKey.getAllowedProjectIds().stream().sorted().toList());
        state.put("created_by", apiKey.getCreatedBy());
        return state;
    }

    private Map<String, Object> ofSchedule(RunScheduleEntity schedule) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("flow_canonical_name", schedule.getFlowCanonicalName());
        state.put("target_branch", schedule.getTargetBranch());
        state.put("flow_repository_alias", schedule.getFlowRepositoryAlias());
        state.put("ai_session_mode", String.valueOf(schedule.getAiSessionMode()));
        state.put("publish_mode", String.valueOf(schedule.getPublishMode()));
        state.put("gate_mode", String.valueOf(schedule.getGateMode()));
        state.put("debug_mode", schedule.isDebugMode());
        state.put("cron_expr", schedule.getCronExpr());
        state.put("timezone", schedule.getTimezone());
        state.put("overlap_strategy", String.valueOf(schedule.getOverlapStrategy()));
        state.put("status", String.valueOf(schedule.getStatus()));
        state.put("project_id", schedule.getProjectId());
        // текст задачи и значения окружения — содержимое: журнал хранит размер и факт изменения
        String request = schedule.getFeatureRequest();
        state.put("work_branch", schedule.getWorkBranch());
        state.put("feature_request_chars", request == null ? 0 : request.length());
        watch(state, "feature_request_changed", request);
        state.put("env_number", jsonObject(schedule.getEnvJson()).size());
        watch(state, "env_changed", schedule.getEnvJson());
        watch(state, "outbound_hooks_changed", schedule.getOutboundHooksJson());
        watch(state, "repository_aliases_changed", schedule.getRepositoryAliasesJson());
        watch(state, "repository_alias_mapping_changed", schedule.getRepositoryAliasMappingJson());
        watch(state, "repository_branch_overrides_changed", schedule.getRepositoryBranchOverridesJson());
        state.put("external_gate_bindings", bindings(schedule.getExternalGateBindingsJson()));
        // сами привязки (адаптер) — не показываются, но их замена должна быть видна
        watch(state, "external_gate_bindings_changed", schedule.getExternalGateBindingsJson());
        return state;
    }

    /** Привязки внешних гейтов — только имена: какие гейты настроены, без адресов и токенов. */
    private Object bindings(String json) {
        return jsonObject(json).keySet().stream().sorted().toList();
    }

    private Map<String, Object> jsonObject(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, JSON_OBJECT);
        } catch (JsonProcessingException unreadable) {
            return new LinkedHashMap<>();
        }
    }
}
