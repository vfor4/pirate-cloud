# afterTool: the edit already happened. We can only tell the agent what is wrong with it.
# The input is JSON, so a tab in the new text arrives as the two characters \t.
event=$(cat)
case "$event" in
  *'\t'*) echo "This project uses spaces, not tabs. Please fix that."; exit 2 ;;
esac
exit 0
