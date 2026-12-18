package ru.hgd.sdlc.application.execution.service;

import freemarker.core.InvalidReferenceException;
import freemarker.core.ParseException;
import freemarker.core.TemplateClassResolver;
import freemarker.template.Configuration;
import freemarker.template.Template;
import freemarker.template.TemplateException;
import freemarker.template.TemplateExceptionHandler;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.project.port.out.ProjectTemplateValidation;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@Service
public class InstructionTemplateRenderer implements ProjectTemplateValidation {
    private static final String TEMPLATE_NAME = "instruction";
    private final Configuration configuration;

    public InstructionTemplateRenderer() {
        Configuration cfg = new Configuration(Configuration.VERSION_2_3_34);
        cfg.setDefaultEncoding(StandardCharsets.UTF_8.name());
        cfg.setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER);
        cfg.setAPIBuiltinEnabled(false);
        cfg.setNewBuiltinClassResolver(TemplateClassResolver.ALLOWS_NOTHING_RESOLVER);
        cfg.setFallbackOnNullLoopVariable(false);
        cfg.setLogTemplateExceptions(false);
        cfg.setWrapUncheckedExceptions(true);
        this.configuration = cfg;
    }

    public boolean hasTemplateSyntax(String instruction) {
        if (instruction == null || instruction.isBlank()) {
            return false;
        }
        return instruction.contains("${")
                || instruction.contains("<#")
                || instruction.contains("[#")
                || instruction.contains("<@")
                || instruction.contains("[@");
    }

    public String renderInstruction(String instruction, Map<String, Object> model) {
        if (!hasTemplateSyntax(instruction)) {
            return instruction;
        }
        return renderTemplate(TEMPLATE_NAME, instruction, model);
    }

    public String renderTemplate(String templateName, String templateText, Map<String, Object> model) {
        try {
            Template template = new Template(templateName, templateText == null ? "" : templateText, configuration);
            StringWriter writer = new StringWriter();
            template.process(model == null ? Map.of() : model, writer);
            return writer.toString();
        } catch (ParseException ex) {
            throw new TemplateRenderException(
                    "TEMPLATE_SYNTAX_ERROR",
                    "Instruction template syntax error: " + simplify(ex.getMessage()),
                    ex
            );
        } catch (InvalidReferenceException ex) {
            throw new TemplateRenderException(
                    "TEMPLATE_VAR_UNRESOLVED",
                    "Instruction template variable is unresolved: " + simplify(ex.getMessageWithoutStackTop()),
                    ex
            );
        } catch (TemplateException ex) {
            throw new TemplateRenderException(
                    "TEMPLATE_SYNTAX_ERROR",
                    "Instruction template rendering failed: " + simplify(ex.getMessageWithoutStackTop()),
                    ex
            );
        } catch (IOException ex) {
            throw new TemplateRenderException(
                    "TEMPLATE_SYNTAX_ERROR",
                    "Instruction template rendering failed: " + simplify(ex.getMessage()),
                ex
            );
        }
    }

    public void validateTemplateSyntax(String templateName, String templateText) {
        try {
            new Template(templateName, templateText == null ? "" : templateText, configuration);
        } catch (ParseException ex) {
            throw new TemplateRenderException(
                    "TEMPLATE_SYNTAX_ERROR",
                    "Instruction template syntax error: " + simplify(ex.getMessage()),
                    ex
            );
        } catch (IOException ex) {
            throw new TemplateRenderException(
                    "TEMPLATE_SYNTAX_ERROR",
                    "Instruction template syntax error: " + simplify(ex.getMessage()),
                    ex
            );
        }
    }

    @Override
    public void validateProjectTemplateSyntax(String fieldName, String template) {
        try {
            validateTemplateSyntax(fieldName, template);
        } catch (TemplateRenderException ex) {
            throw new ValidationException(fieldName + " is invalid: " + ex.getMessage());
        }
    }

    private String simplify(String message) {
        if (message == null) {
            return "unknown error";
        }
        String normalized = message.replace('\n', ' ').trim();
        return normalized.length() <= 400 ? normalized : normalized.substring(0, 400);
    }

    public static class TemplateRenderException extends RuntimeException {
        private final String errorCode;

        public TemplateRenderException(String errorCode, String message, Throwable cause) {
            super(message, cause);
            this.errorCode = errorCode;
        }

        public String getErrorCode() {
            return errorCode;
        }
    }
}
