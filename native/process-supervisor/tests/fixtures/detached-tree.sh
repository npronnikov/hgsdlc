trap '' TERM
echo $$ > root
setsid /bin/sh -c '/bin/sh -c "exec sleep 60" >/dev/null &
  /bin/sh -c "echo \$\$ > writer; while :; do printf x >> heartbeat; sleep .03; done" >/dev/null &' &
wait
exec sleep 60
