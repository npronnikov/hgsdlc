package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportQueries;

@Import(BenchmarkReportQueries.class)
class WorkerBenchmarkReportReadsConfiguration {
}
