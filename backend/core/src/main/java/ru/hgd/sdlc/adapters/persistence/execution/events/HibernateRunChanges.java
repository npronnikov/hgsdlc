package ru.hgd.sdlc.adapters.persistence.execution.events;

import org.hibernate.boot.Metadata;
import org.hibernate.boot.spi.BootstrapContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PostDeleteEvent;
import org.hibernate.event.spi.PostDeleteEventListener;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.event.spi.PostUpdateEventListener;
import org.hibernate.integrator.spi.Integrator;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.service.spi.SessionFactoryServiceRegistry;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.execution.GateReviewCycleEntity;
import ru.hgd.sdlc.domain.execution.GateReviewReplyEntity;
import ru.hgd.sdlc.domain.execution.GateReviewSlotEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;

/** Hibernate's post-write hooks observe actual dirty inserts/updates/deletes, including managed entities. */
public final class HibernateRunChanges implements Integrator, PostInsertEventListener, PostUpdateEventListener,
        PostDeleteEventListener {
    private final TransactionalRunChanges changes;

    public HibernateRunChanges(TransactionalRunChanges changes) {
        this.changes = changes;
    }

    @Override
    public void integrate(Metadata metadata, BootstrapContext bootstrapContext, SessionFactoryImplementor factory) {
        var registry = factory.getServiceRegistry().getService(EventListenerRegistry.class);
        registry.appendListeners(EventType.POST_INSERT, this);
        registry.appendListeners(EventType.POST_UPDATE, this);
        registry.appendListeners(EventType.POST_DELETE, this);
    }

    @Override
    public void disintegrate(SessionFactoryImplementor factory, SessionFactoryServiceRegistry registry) {
        // The EventListenerRegistry is owned by the SessionFactory.
    }

    @Override
    public boolean requiresPostCommitHandling(EntityPersister persister) {
        return false;
    }

    @Override
    public void onPostInsert(PostInsertEvent event) {
        if (event.getEntity() instanceof RunEntity run) {
            changes.record(run.getId(), RunChangeKind.CREATED);
        } else {
            recordChild(event.getEntity());
        }
    }

    @Override
    public void onPostUpdate(PostUpdateEvent event) {
        if (event.getEntity() instanceof RunEntity run) {
            changes.record(run.getId(), RunChangeKind.RUN_CHANGED);
        } else {
            recordChild(event.getEntity());
        }
    }

    @Override
    public void onPostDelete(PostDeleteEvent event) {
        if (event.getEntity() instanceof RunEntity run) {
            changes.removed(run.getId(), run.getProjectId());
        } else {
            recordChild(event.getEntity());
        }
    }

    private void recordChild(Object entity) {
        switch (entity) {
            case GateInstanceEntity gate -> changes.record(gate.getRunId(), RunChangeKind.GATE_CHANGED);
            case NodeExecutionEntity attempt -> changes.record(attempt.getRunId(), RunChangeKind.ATTEMPT_CHANGED);
            case RunRepositoryEntity repository -> changes.record(repository.getRunId(), RunChangeKind.REPOSITORY_CHANGED);
            case ExternalGateExecutionEntity external -> changes.record(external.getRunId(), RunChangeKind.GATE_CHANGED);
            case GateReviewCycleEntity cycle -> changes.gate(cycle.getGateId());
            case GateReviewSlotEntity slot -> changes.cycle(slot.getReviewCycleId());
            case GateReviewCommentEntity comment -> changes.gate(comment.getGateId());
            case GateReviewReplyEntity reply -> changes.gate(reply.getGateId());
            case AuditEventEntity audit -> changes.record(audit.getRunId(), RunChangeKind.AUDIT_CHANGED);
            default -> { }
        }
    }
}
