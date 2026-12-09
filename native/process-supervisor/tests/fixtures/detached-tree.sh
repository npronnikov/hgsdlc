trap '' TERM
echo $$ > root
setsid /bin/sh -c '/bin/sh -c "exec sleep 60" >/dev/null &
  /bin/sh -c "echo \$\$ > writer; exec sleep 60" >/dev/null &' &
wait
exec sleep 60
