package ru.hgd.sdlc.application.execution.port.out;

public interface ScheduleLeadership {
    void lockElection();

    boolean lockCurrentLeader();

    boolean isCurrentLeader();
}
