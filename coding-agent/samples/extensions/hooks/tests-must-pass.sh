# stop: exit code 2 sends the agent back to work. It can do that three times per turn.
[ -f test.sh ] || exit 0
output=$(bash test.sh 2>&1) && exit 0
echo "bash test.sh still fails:"
echo "$output" | tail -n 20
exit 2
