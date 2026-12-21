package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.settings.RuntimeSettingsAssembler;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Секреты настроек каталога — закрытый ключ клиентского сертификата, SSH-ключ и его парольная
 * фраза: в {@code system_settings} лежит ссылка на зашифрованное значение, а не сам секрет.
 * Запрос идёт через настоящий конвейер, сохранённое читается из базы.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CatalogSecretsAtRestTest {

    private static final String CERTIFICATE_KEY = SettingsService.CATALOG_GIT_CERTIFICATE_KEY;
    private static final String SSH_KEY = SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY;
    private static final String SSH_PASSPHRASE = SettingsService.CATALOG_GIT_SSH_PASSPHRASE;
    private static final List<String> SECRET_KEYS = List.of(CERTIFICATE_KEY, SSH_KEY, SSH_PASSPHRASE);

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private RuntimeSettingsAssembler assembler;

    @AfterEach
    void clearSecrets() throws Exception {
        save(Map.of("git_certificate_key", "", "git_ssh_private_key", "", "git_ssh_passphrase", ""));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "catalog.git.certificate_key|git_certificate_key",
            "catalog.git.ssh_private_key|git_ssh_private_key",
            "catalog.git.ssh_passphrase|git_ssh_passphrase"})
    void secretIsStoredAsAnEncryptedReferenceAndReadBackMasked(String key, String field) throws Exception {
        String canary = "canary-" + field;

        mockMvc.perform(put("/api/settings/catalog").header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(field, canary))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data." + field).value("***"));

        // в настройках — только ссылка, в таблице секретов — только шифротекст
        String reference = storedValue(key);
        assertThat(reference).startsWith("encdb://").doesNotContain(canary);
        assertThat(ciphertextOf(reference)).startsWith("v1:").doesNotContain(canary);
        mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data." + field).value("***"));

        // секрет снят: настройка пуста, шифротекст удалён
        save(Map.of(field, ""));

        assertThat(storedValue(key)).isEmpty();
        assertThat(ciphertextOf(reference)).isNull();
        mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data." + field).value(""));
    }

    @Test
    void replacingTheSecretDropsThePreviousCiphertext() throws Exception {
        save(Map.of("git_certificate_key", "first-certificate-key"));
        String first = storedValue(CERTIFICATE_KEY);

        save(Map.of("git_certificate_key", "second-certificate-key"));

        assertThat(storedValue(CERTIFICATE_KEY)).startsWith("encdb://").isNotEqualTo(first);
        assertThat(ciphertextOf(first)).isNull();
        assertThat(ciphertextOf(storedValue(CERTIFICATE_KEY))).isNotNull();
    }

    @Test
    void plainSecretsWrittenBeforeProtectionAreMovedToTheEncryptedStore() throws Exception {
        // значения, записанные открытым текстом прежней версией платформы
        for (String key : SECRET_KEYS) {
            storePlainValue(key, "legacy-plain-value-of-" + key);
        }

        // старт узла
        assembler.protectLegacySettingSecretsAtStartup();

        for (String key : SECRET_KEYS) {
            assertThat(storedValue(key)).startsWith("encdb://").doesNotContain("legacy-plain-value");
            assertThat(ciphertextOf(storedValue(key))).isNotNull();
        }
        mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.git_certificate_key").value("***"))
                .andExpect(jsonPath("$.data.git_ssh_private_key").value("***"))
                .andExpect(jsonPath("$.data.git_ssh_passphrase").value("***"));
        // повторный запуск ничего не меняет
        Map<String, String> references = Map.of(
                CERTIFICATE_KEY, storedValue(CERTIFICATE_KEY),
                SSH_KEY, storedValue(SSH_KEY),
                SSH_PASSPHRASE, storedValue(SSH_PASSPHRASE));
        Timestamp updatedAt = updatedAt(CERTIFICATE_KEY);
        assembler.protectLegacySettingSecretsAtStartup();
        references.forEach((key, reference) -> {
            assertThat(storedValue(key)).isEqualTo(reference);
            assertThat(ciphertextOf(reference)).isNotNull();
        });
        assertThat(updatedAt(CERTIFICATE_KEY)).isEqualTo(updatedAt);

        // значение, записанное открытым текстом узлом прежней версии во время поэтапного обновления,
        // переносится тем же сохранением настроек
        storePlainValue(CERTIFICATE_KEY, "plain-value-of-an-old-node");
        mockMvc.perform(put("/api/settings/catalog").header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());

        assertThat(storedValue(CERTIFICATE_KEY)).startsWith("encdb://").doesNotContain("plain-value-of-an-old-node");
        assertThat(jdbc.queryForObject("SELECT updated_by FROM system_settings WHERE setting_key = ?", String.class,
                CERTIFICATE_KEY)).isEqualTo("admin");
    }

    @Test
    void unreadableStoredSecretIsReportedAsNotSetAndDoesNotBreakSettings() throws Exception {
        save(Map.of("git_certificate_key", "key-that-will-become-unreadable"));
        // ключ шифрования сменён или потерян: шифротекст не раскрывается
        jdbc.update("UPDATE secret_store_entries SET ciphertext = 'v1:bm90LWEtY2lwaGVydGV4dA==' WHERE id = ?",
                secretId(storedValue(CERTIFICATE_KEY)));

        mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.git_certificate_key").value(""));
        // ссылка не затирается пустым значением, пока администратор не введёт секрет заново
        assertThat(storedValue(CERTIFICATE_KEY)).startsWith("encdb://");
    }

    private void save(Map<String, String> secrets) throws Exception {
        mockMvc.perform(put("/api/settings/catalog").header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(secrets)))
                .andExpect(status().isOk());
    }

    /** Пишет в базу так, как писала прежняя версия платформы: открытым текстом. */
    private void storePlainValue(String key, String value) {
        jdbc.update("MERGE INTO system_settings (setting_key, setting_value, updated_at, updated_by) KEY (setting_key)"
                + " VALUES (?, ?, CURRENT_TIMESTAMP, 'seed')", key, value);
    }

    private String storedValue(String key) {
        return jdbc.queryForObject("SELECT setting_value FROM system_settings WHERE setting_key = ?", String.class, key);
    }

    private Timestamp updatedAt(String key) {
        return jdbc.queryForObject("SELECT updated_at FROM system_settings WHERE setting_key = ?", Timestamp.class, key);
    }

    /** Шифротекст секрета, на который указывает ссылка; null — секрета с таким идентификатором нет. */
    private String ciphertextOf(String reference) {
        return jdbc.queryForList("SELECT ciphertext FROM secret_store_entries WHERE id = ?", String.class, secretId(reference))
                .stream().findFirst().orElse(null);
    }

    private static UUID secretId(String reference) {
        return UUID.fromString(reference.substring("encdb://".length()));
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }
}
