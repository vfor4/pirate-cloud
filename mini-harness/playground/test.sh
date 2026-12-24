#!/bin/sh
# Compiles outside the workspace, so no class files are left behind.
out=$(mktemp -d) && javac -d "$out" *.java && java -cp "$out" PricesTest
