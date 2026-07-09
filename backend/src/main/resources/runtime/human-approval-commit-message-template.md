hgdlc(approve): gate=${gate.id} run=${run.id}

Gate-Id: ${gate.id}
Run-Id: ${run.id}
Decision: approve
<#if approver.username??>Approved-By: ${approver.username}
</#if><#if gate.comment??>
Gate-Comment:
${gate.comment}
</#if>
