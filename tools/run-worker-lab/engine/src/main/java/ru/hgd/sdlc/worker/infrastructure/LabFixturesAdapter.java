package ru.hgd.sdlc.worker.infrastructure;

import java.nio.file.Path;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.worker.application.port.out.FixtureRepositoryPort;

@Component
public class LabFixturesAdapter implements FixtureRepositoryPort {
    public static final List<String> ALIASES = List.of("app", "lib");
    public static final String SOURCE_REF = "refs/heads/main";
    private final Path root;

    public LabFixturesAdapter(@Value("${lab.fixtures}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @Override
    public List<String> aliases() {
        return ALIASES;
    }

    @Override
    public Path origin(String alias) {
        if (!ALIASES.contains(alias)) throw new IllegalArgumentException("Unknown fixture alias");
        return root.resolve(alias + ".git");
    }
}
