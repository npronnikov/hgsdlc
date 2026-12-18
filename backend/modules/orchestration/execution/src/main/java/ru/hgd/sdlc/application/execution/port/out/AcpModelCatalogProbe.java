package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;

import java.util.List;

@FunctionalInterface
public interface AcpModelCatalogProbe {
    List<AcpModelInfo> probeModels(String codingAgent);
}
