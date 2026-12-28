package ru.hgd.sdlc.testing.postgres;

import com.github.dockerjava.api.command.InspectContainerResponse;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.UUID;

/**
 * База на общем контейнере {@link SharedPostgresServer} с интерфейсом {@link PostgreSQLContainer}.
 * Жизненный цикл как у контейнера: {@link #start()} создаёт базу из шаблона, {@link #stop()} удаляет её
 * вместе с подключениями; повторный {@code start()} создаёт базу заново.
 */
final class ClonedDatabase extends PostgreSQLContainer<ClonedDatabase> {

    private static final int OWNER_NAME_LIMIT = 36;

    private final boolean migrated;
    private final String name;
    private boolean started;

    ClonedDatabase(boolean migrated) {
        super(SharedPostgresServer.IMAGE);
        this.migrated = migrated;
        this.name = "t_" + owner() + "_" + Long.toHexString(UUID.randomUUID().getLeastSignificantBits() & 0xFFFFFF);
    }

    @Override
    public synchronized void start() {
        if (started) {
            return;
        }
        SharedPostgresServer.get().createDatabase(name, migrated);
        started = true;
    }

    @Override
    public synchronized void stop() {
        if (!started) {
            return;
        }
        started = false;
        SharedPostgresServer current = SharedPostgresServer.current();
        if (current != null) {
            current.dropDatabase(name);
        }
    }

    @Override
    public boolean isRunning() {
        return started && SharedPostgresServer.current() != null;
    }

    @Override
    public String getJdbcUrl() {
        return "jdbc:postgresql://" + server().getHost() + ":" + server().getMappedPort(POSTGRESQL_PORT)
                + "/" + name + "?loggerLevel=OFF";
    }

    @Override
    public String getDatabaseName() {
        return name;
    }

    @Override
    public String getUsername() {
        return server().getUsername();
    }

    @Override
    public String getPassword() {
        return server().getPassword();
    }

    @Override
    public String getHost() {
        return server().getHost();
    }

    @Override
    public Integer getMappedPort(int port) {
        return server().getMappedPort(port);
    }

    @Override
    public String getContainerId() {
        return server().getContainerId();
    }

    @Override
    public InspectContainerResponse getContainerInfo() {
        return server().getContainerInfo();
    }

    @Override
    public Container.ExecResult execInContainer(Charset outputCharset, String... command)
            throws UnsupportedOperationException, IOException, InterruptedException {
        return server().execInContainer(outputCharset, command);
    }

    @Override
    public Container.ExecResult execInContainer(String... command)
            throws UnsupportedOperationException, IOException, InterruptedException {
        return server().execInContainer(command);
    }

    @Override
    public void copyFileToContainer(MountableFile mountableFile, String pathInContainer) {
        server().copyFileToContainer(mountableFile, pathInContainer);
    }

    @Override
    public void copyFileToContainer(Transferable transferable, String pathInContainer) {
        server().copyFileToContainer(transferable, pathInContainer);
    }

    private PostgreSQLContainer<?> server() {
        return SharedPostgresServer.require().container();
    }

    /** Имя базы начинается с простого имени класса-владельца: по нему виден источник базы в {@code pg_stat_activity}. */
    private static String owner() {
        String caller = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                .walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                        .filter(type -> !type.getName().startsWith(TestPostgres.class.getPackageName() + "."))
                        .map(Class::getSimpleName)
                        .findFirst()
                        .orElse("database"));
        String sanitized = caller.replaceAll("[^A-Za-z0-9]", "_");
        return sanitized.length() > OWNER_NAME_LIMIT ? sanitized.substring(0, OWNER_NAME_LIMIT) : sanitized;
    }
}
