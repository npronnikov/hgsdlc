package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import freemarker.core.Environment;
import freemarker.core.InvalidReferenceException;
import freemarker.core.NonStringOrTemplateOutputException;
import freemarker.core.TemplateClassResolver;
import freemarker.template.Configuration;
import freemarker.template.SimpleObjectWrapper;
import freemarker.template.Template;
import freemarker.template.TemplateException;
import freemarker.template.TemplateExceptionHandler;
import freemarker.template.TemplateModel;
import freemarker.template.utility.DeepUnwrap;
import ru.hgd.sdlc.application.externalgate.model.RequestParameter;
import ru.hgd.sdlc.application.externalgate.model.RequestParameterException;

import java.io.IOException;
import java.io.Writer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/** Deterministic parameter evaluation against the persisted run/env model. */
public final class ExternalGateParameterValueResolver {
    private static final Configuration CONFIG = configuration();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectMapper ASCII_JSON = new ObjectMapper()
            .configure(JsonWriteFeature.ESCAPE_NON_ASCII.mappedFeature(), true);
    private static final int MAX_VALUE_CHARS = 256 * 1024;

    public boolean isCallbackUrl(String text) {
        String expression = ParameterTemplateInspector.singleExpression(compile(text));
        return "gate.callback_url".equals(expression) || "gate[\"callback_url\"]".equals(expression);
    }

    public Set<String> referencedEnvironment(String text) {
        return ParameterTemplateInspector.inspect(compile(text));
    }

    public List<RequestParameter> resolve(List<RequestParameter> parameters, Map<String, Object> model) {
        return parameters.stream().map(parameter -> resolve(parameter, model)).toList();
    }

    public RequestParameter resolve(RequestParameter parameter, Map<String, Object> model) {
        try {
            Template template = compile(parameter.value());
            ParameterTemplateInspector.inspect(template);
            String expression = ParameterTemplateInspector.singleExpression(template);
            LimitedWriter writer = new LimitedWriter();
            if (expression == null) {
                template.process(model, writer);
            } else {
                // The expression has already been parsed and validated. Only this internal
                // assignment is executable; user directives are never admitted by the inspector.
                Template capture = new Template("parameter-value", "<#assign __value = (" + expression + ")>", CONFIG);
                Environment environment = capture.createProcessingEnvironment(model, Writer.nullWriter());
                environment.process();
                TemplateModel nativeValue = environment.getVariable("__value");
                Object value = nativeValue == null ? null : DeepUnwrap.unwrap(nativeValue);
                if (value == null) throw new RequestParameterException("TEMPLATE_VAR_UNRESOLVED", "value");
                if (value instanceof String || value instanceof Number || value instanceof Boolean) {
                    writer.write(value.toString());
                } else if (value instanceof List<?> || value instanceof Map<?, ?>) {
                    (parameter.in() == RequestParameter.Location.HEADER ? ASCII_JSON : JSON).writeValue(writer, value);
                } else {
                    throw new RequestParameterException("PARAMETER_VALUE_TYPE_INVALID", "value");
                }
            }
            String value = writer.toString();
            ExternalGateRequestParameters.validateValue(parameter.name(), parameter.in(), value);
            return new RequestParameter(parameter.name(), value, parameter.in());
        } catch (RequestParameterException ex) {
            throw ex.at(parameter.in().name().toLowerCase(Locale.ROOT) + " parameter " + parameter.name());
        } catch (InvalidReferenceException ex) {
            throw error(parameter, "TEMPLATE_VAR_UNRESOLVED");
        } catch (NonStringOrTemplateOutputException ex) {
            throw error(parameter, "PARAMETER_VALUE_TYPE_INVALID");
        } catch (TemplateException | IOException ex) {
            throw error(parameter, "TEMPLATE_SYNTAX_ERROR");
        }
    }

    private static RequestParameterException error(RequestParameter parameter, String code) {
        return new RequestParameterException(code, parameter.in().name().toLowerCase(Locale.ROOT)
                + " parameter " + parameter.name());
    }

    private static Template compile(String text) {
        try { return new Template("request-parameter", text, CONFIG); }
        catch (IOException ex) { throw new RequestParameterException("TEMPLATE_SYNTAX_ERROR", "parameter value"); }
    }

    private static Configuration configuration() {
        Configuration config = new Configuration(Configuration.VERSION_2_3_34);
        config.setDefaultEncoding("UTF-8");
        config.setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER);
        config.setAPIBuiltinEnabled(false);
        config.setNewBuiltinClassResolver(TemplateClassResolver.ALLOWS_NOTHING_RESOLVER);
        config.setObjectWrapper(new SimpleObjectWrapper(Configuration.VERSION_2_3_34));
        config.setLogTemplateExceptions(false);
        config.setWrapUncheckedExceptions(true);
        config.setFallbackOnNullLoopVariable(false);
        config.setWhitespaceStripping(false);
        config.setInterpolationSyntax(Configuration.DOLLAR_INTERPOLATION_SYNTAX);
        config.setLocale(Locale.ROOT);
        config.setTimeZone(TimeZone.getTimeZone("UTC"));
        config.setNumberFormat("computer");
        config.setBooleanFormat("c");
        return config;
    }

    private static final class LimitedWriter extends Writer {
        private final StringBuilder text = new StringBuilder();
        @Override public void write(char[] chars, int offset, int length) {
            if ((long) text.length() + length > MAX_VALUE_CHARS) {
                throw new RequestParameterException("REQUEST_PARAMETER_LIMIT_EXCEEDED", "parameter value");
            }
            text.append(chars, offset, length);
        }
        @Override public void flush() { }
        @Override public void close() { }
        @Override public String toString() { return text.toString(); }
    }
}
