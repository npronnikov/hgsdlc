package ru.hgd.sdlc.domain.catalog.workflow;

public final class TransitionName {
    public static final String ON_SUCCESS = "on_success";
    public static final String ON_FAILURE = "on_failure";
    public static final String ON_APPROVE = "on_approve";
    public static final String ON_REWORK = "on_rework";
    public static final String ON_SUBMIT = "on_submit";
    public static final String ON_TIMEOUT = "on_timeout";
    public static final String IMPLICIT_FAILURE = "implicit_failure";

    private TransitionName() {}
}
