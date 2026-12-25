# beforeTool: exit code 2 blocks the call, and the agent reads what we print.
event=$(cat)
case "$event" in
  *"git push"*) echo "Pushing is my job. Commit, and tell me when it is ready."; exit 2 ;;
esac
exit 0
