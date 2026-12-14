hgdlc(takeover): handoff snapshot gate=${gate.id} run=${run.id}<#if takeover.username?? || takeover.comment??>

<#if takeover.username??>Takeover-Started-By: ${takeover.username}</#if><#if takeover.username?? && takeover.comment??>
</#if><#if takeover.comment??>Takeover-Comment: ${takeover.comment}</#if></#if>
