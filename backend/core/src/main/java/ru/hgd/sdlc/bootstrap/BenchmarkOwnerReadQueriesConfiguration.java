package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkCaseOwnership;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeCatalog;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceAccess;

@Configuration(proxyBeanMethods = false)
@Import({BenchmarkCaseOwnership.class, BenchmarkJudgeCatalog.class, BenchmarkJudgeLogLookup.class, BenchmarkSourceAccess.class})
public class BenchmarkOwnerReadQueriesConfiguration {
}
