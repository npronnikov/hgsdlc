package ru.hgd.sdlc.application.catalog.rule.port.in;

import ru.hgd.sdlc.application.catalog.rule.command.DeleteRuleDraftCommand;
import ru.hgd.sdlc.application.catalog.rule.command.RequestRuleDeprecationCommand;
import ru.hgd.sdlc.application.catalog.rule.command.SaveRuleCommand;
import ru.hgd.sdlc.application.catalog.rule.result.RuleResult;

public interface RuleCommandUseCase {
    RuleResult save(SaveRuleCommand command);

    RuleResult requestDeprecation(RequestRuleDeprecationCommand command);

    void deleteDraft(DeleteRuleDraftCommand command);
}
