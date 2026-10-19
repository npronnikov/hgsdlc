# Final review controller rulings

Verbatim controller ledger entries for the twelve declined-to-judge items in final-review.md. These record limits and scope, not waived requirements.

Final: Ruling: Declined1 — Distributed/multi-JVM and live PostgreSQL remain unverified; localH2/JVM proof only. Cost if wrong: assumingotherwise risks duplicate external side effects or different DB locks.

Final: Ruling: Declined2 — No automatic postcommit/predispatch crash delivery claim; existing CRASHED/manualrecover remains. Cost if wrong: assumingautomaticdelivery can leave work waiting for manual recovery.

Final: Ruling: Declined3 — Live SCM/AI/infrastructure/deployment and browserconnectedtobackend are separate acceptance. Cost if wrong: deployment can expose credentials/network/provider problems absent localproof.

Final: Ruling: Declined4 — Applicationlocks do not support arbitrary externalGitwriters/manualDBtampering. Cost if wrong: outsidewriters can invalidate checkpoints and require manual recovery.

Final: Ruling: Declined5 — No freshuserrow/instantrevocation guarantee midrequest; loadedprincipal checks and future authreload. Cost if wrong: alreadyrunningrequest mayfinish after administrator revocation.

Final: Ruling: Declined6 — Storedsnippet is historical selection, not attested wholefile immutableworkspace. Cost if wrong: treating it as trusted snapshot misrepresents uncommitted or clientchosen text.

Final: Ruling: Declined7 — Restoreinputpath I1 but do not add new inputroleUX/history feature. Cost if wrong: expandedinput usecases mayneed separatelydesigned editor/history behavior.

Final: Ruling: Declined8 — Preservegeneralwarningnoise/oldAntDflake as maintenance, not rootcausefixedclaim. Cost if wrong: undetectedflake canrecur and warnings canobscure unrelatedfailures.

Final: Ruling: Declined9 — Leave byteunchanged malformedvisual-formmetadata outsideapprovalfeature; explicitreport. Cost if wrong: strictimport of that existing catalog metadata canfail.

Final: Ruling: Declined10 — Sixbackend/fourfrontendskips and untestedplatforms remain unverified, nevercountedpass. Cost if wrong: targetplatform/native behavior can differ.

Final: Ruling: Declined11 — No inventedscale/commentvolume/bundlebudget claim; actualscanM1 entersfixwave. Cost if wrong: largehistory/volume/performance mayneed measuredlimits evenafter narrowfilterfix.

Final: Ruling: Declined12 — No livemigration/oldruninventory/republish/push/merge/deploy/sync/archive performed orauthorized. Cost if wrong: release without runbook can encounter intentionallyunsupported oldruns.
