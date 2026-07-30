# Copyright 2026 The snakeyaml-engine-clj Contributors
# SPDX-License-Identifier: Apache-2.0

R := https://github.com/makeplus/makes
M := .cache/makes
$(shell [ -d '$M' ] || git clone -q $R '$M')

SNAKEYAML_ENGINE_DIR ?= ../snakeyaml-engine
YAMLSCRIPT_DIR ?= ../yamlscript
YAMLSCRIPT_COMMIT := a138aa34a80357410f25c59209b6bc555fc211dd
YAMLSCRIPT_OVERLAY := .cache/yamlscript
YAMLSCRIPT_NATIVE_DIR := .cache/yamlscript-native
YAMLSCRIPT_NATIVE_OVERLAY := $(YAMLSCRIPT_NATIVE_DIR)/source
YAMLSCRIPT_NATIVE_JAVA := $(YAMLSCRIPT_NATIVE_DIR)/ys-java-snake
YAMLSCRIPT_NATIVE_CLJ := $(YAMLSCRIPT_NATIVE_DIR)/ys-clojure-port
SNAKEYAML_COMMIT := 5503e17ffe8a1b96e10e0610905ca4815f032df9
ORACLE_DIR := .cache/oracle/snakeyaml-engine
ORACLE_JAR := $(ORACLE_DIR)/target/snakeyaml-engine-3.1-SNAPSHOT.jar
ORACLE_TSV := .cache/snakeyaml-oracle.tsv
COMMENT_ORACLE_TSV := .cache/snakeyaml-comment-oracle.tsv

.PHONY: default test test-glj test-gloat test-release check jar \
	release release-check release-bump release-validate release-test \
	release-tag release-deploy release-mark-deployed release-push check-all \
	test-suite oracle integration test-yamlscript bench bench-native \
	bench-yamlscript-native

include $(M)/init.mk
include $(M)/lein.mk
include $(M)/glojure.mk
include $(M)/gloat.mk
include $(M)/clean.mk
include $(M)/shell.mk

MAKES-CLEAN := \
  .cpcache \
  .lein-failures \
  target \
  pom.xml \

default:: test

test: $(LEIN) deps.edn
	lein test

test-glj: $(GLJ)
	GLJ_CLASSPATH=src:test glj -e \
	  "(require 'snakeyaml-engine.test-runner) \
	   (snakeyaml-engine.test-runner/-main)"

test-release:
	bash test/release.sh

check: test test-glj test-gloat test-release

jar: $(LEIN) deps.edn
	lein jar

release: $(LEIN) deps.edn
	$(MAKE) release-check VERSION='$(VERSION)'
	$(MAKE) release-bump VERSION='$(VERSION)'
	$(MAKE) release-validate VERSION='$(VERSION)'
	$(MAKE) release-test VERSION='$(VERSION)'
	$(MAKE) release-tag VERSION='$(VERSION)'
	$(MAKE) release-deploy VERSION='$(VERSION)'
	$(MAKE) release-push VERSION='$(VERSION)'

release-check:
	bash util/release-check '$(VERSION)'

release-bump: release-check $(LEIN)
	lein change version set '"$(VERSION)"'
	@test "$$(git diff --name-only)" = project.clj || \
	  { echo "version bump must change only project.clj"; exit 1; }
	@test -z "$$(git ls-files --others --exclude-standard)" || \
	  { echo "version bump created untracked files"; exit 1; }
	git add project.clj
	git commit -m 'Release $(VERSION)'

release-validate: $(LEIN)
	bash util/release-state '$(VERSION)'
	$(MAKE) jar
	@test -z "$$(git status --porcelain)" || \
	  { echo "packaging changed the git tree"; exit 1; }
	@test -f 'target/snakeyaml-engine-$(VERSION).jar'
	@unzip -p 'target/snakeyaml-engine-$(VERSION).jar' \
	  META-INF/maven/org.yamlstar/snakeyaml-engine/pom.xml | \
	  grep -Fq '<version>$(VERSION)</version>'
	@unzip -l 'target/snakeyaml-engine-$(VERSION).jar' | \
	  grep -Fq \
	    META-INF/leiningen/org.yamlstar/snakeyaml-engine/License

release-test:
	bash util/release-state '$(VERSION)'
	$(MAKE) check-all
	@test -z "$$(git status --porcelain)" || \
	  { echo "tests changed the git tree"; exit 1; }

release-tag:
	bash util/release-state '$(VERSION)'
	@! git rev-parse --verify --quiet \
	  'refs/tags/v$(VERSION)' >/dev/null || \
	  { echo "tag v$(VERSION) already exists"; exit 1; }
	@test -z "$$(git ls-remote --tags origin \
	  'refs/tags/v$(VERSION)')" || \
	  { echo "remote tag v$(VERSION) already exists"; exit 1; }
	git tag -a 'v$(VERSION)' -m 'Release $(VERSION)'

release-deploy: $(LEIN)
	bash util/release-state '$(VERSION)'
	@test "$$(git rev-list -n 1 'v$(VERSION)')" = "$$(git rev-parse HEAD)" || \
	  { echo "tag v$(VERSION) does not point to HEAD"; exit 1; }
	@[ -n "$$CLOJARS_USERNAME" ] && [ -n "$$CLOJARS_PASSWORD" ] || \
	  { echo "CLOJARS_USERNAME and CLOJARS_PASSWORD must be set"; exit 1; }
	@test ! -e '.cache/release/$(VERSION).deployed' || \
	  { echo "version $(VERSION) is already marked deployed"; exit 1; }
	lein deploy clojars
	mkdir -p .cache/release
	touch '.cache/release/$(VERSION).deployed'

release-mark-deployed:
	@test "$(DEPLOYED)" = 1 || \
	  { echo "usage: make release-mark-deployed VERSION=x.y.z DEPLOYED=1"; \
	    exit 1; }
	bash util/release-state '$(VERSION)'
	@test "$$(git rev-list -n 1 'v$(VERSION)')" = "$$(git rev-parse HEAD)" || \
	  { echo "tag v$(VERSION) does not point to HEAD"; exit 1; }
	mkdir -p .cache/release
	touch '.cache/release/$(VERSION).deployed'

release-push:
	bash util/release-state '$(VERSION)'
	@test -e '.cache/release/$(VERSION).deployed' || \
	  { echo "missing successful deploy marker for $(VERSION)"; exit 1; }
	@test "$$(git rev-list -n 1 'v$(VERSION)')" = "$$(git rev-parse HEAD)" || \
	  { echo "tag v$(VERSION) does not point to HEAD"; exit 1; }
	git push --atomic origin main 'v$(VERSION)'
	@echo "Released org.yamlstar/snakeyaml-engine $(VERSION)."

check-all: check test-suite integration

test-suite: $(LEIN) $(ORACLE_TSV) $(COMMENT_ORACLE_TSV)
	SNAKEYAML_TEST_SUITE_DIR='$(SNAKEYAML_ENGINE_DIR)/src/test/resources/comprehensive-test-suite-data' \
	SNAKEYAML_ORACLE_TSV='$(abspath $(ORACLE_TSV))' \
	SNAKEYAML_COMMENT_ORACLE_TSV='$(abspath $(COMMENT_ORACLE_TSV))' \
	  lein with-profile +test-suite test snakeyaml-engine.conformance-test

oracle: $(ORACLE_TSV)

$(ORACLE_DIR)/pom.xml:
	mkdir -p '$(ORACLE_DIR)'
	git -C '$(SNAKEYAML_ENGINE_DIR)' archive '$(SNAKEYAML_COMMIT)' | \
	  tar -x -C '$(ORACLE_DIR)'

$(ORACLE_JAR): $(ORACLE_DIR)/pom.xml
	JAVA_HOME='$(JAVA-HOME)' $(MAVEN) -q -f '$(ORACLE_DIR)/pom.xml' \
	  -Dmaven.repo.local='$(abspath .cache/m2)' -DskipTests package

.cache/oracle/classes/SnakeYamlOracle.class: dev/SnakeYamlOracle.java $(ORACLE_JAR)
	mkdir -p .cache/oracle/classes
	'$(JAVA-HOME)/bin/javac' -cp '$(ORACLE_JAR)' \
	  -d .cache/oracle/classes $<

$(ORACLE_TSV): .cache/oracle/classes/SnakeYamlOracle.class
	'$(JAVA)' -cp '.cache/oracle/classes:$(ORACLE_JAR)' \
	  SnakeYamlOracle \
	  '$(SNAKEYAML_ENGINE_DIR)/src/test/resources/comprehensive-test-suite-data' \
	  > '$@'

$(COMMENT_ORACLE_TSV): .cache/oracle/classes/SnakeYamlOracle.class \
  $(wildcard test/resources/comment-cases/*/in.yaml)
	'$(JAVA)' -cp '.cache/oracle/classes:$(ORACLE_JAR)' \
	  SnakeYamlOracle test/resources/comment-cases --comments > '$@'

integration: test-yamlscript test-gloat

$(YAMLSCRIPT_OVERLAY)/.ready:
	rm -rf -- '$(YAMLSCRIPT_OVERLAY)'
	mkdir -p '$(YAMLSCRIPT_OVERLAY)'
	git -C '$(YAMLSCRIPT_DIR)' archive '$(YAMLSCRIPT_COMMIT)' | \
	  tar -x -C '$(YAMLSCRIPT_OVERLAY)'
	touch '$@'

test-yamlscript: $(LEIN) $(YAMLSCRIPT_OVERLAY)/.ready \
  integration/yamlscript/parser.clj
	cp integration/yamlscript/parser.clj \
	  '$(YAMLSCRIPT_OVERLAY)/core/src/yamlscript/parser.clj'
	cd '$(YAMLSCRIPT_OVERLAY)/core' && \
	  '$(abspath $(LEIN))' \
	  update-in :source-paths conj '"$(abspath src)"' -- \
	  test yamlscript.parser-test

bench: $(GLJ)
	GLJ_CLASSPATH=src:bench glj -e \
	  "(require 'snakeyaml-engine.benchmark) \
	   (snakeyaml-engine.benchmark/-main)"

test-gloat: .cache/native-smoke
	test "$$(.cache/native-smoke)" = ok

.cache/native-smoke: \
  bench/snakeyaml_engine/native_smoke.clj \
  $(wildcard src/snakeyaml_engine/*.cljc) \
  $(GLOAT)
	rm -rf -- .cache/gloat-src
	mkdir -p .cache/gloat-src/snakeyaml_engine
	for file in src/snakeyaml_engine/*.cljc; do \
	  name=$$(basename "$$file" .cljc); \
	  cp "$$file" ".cache/gloat-src/snakeyaml_engine/$$name.clj"; \
	done
	cp bench/snakeyaml_engine/native_smoke.clj \
	  .cache/gloat-src/snakeyaml_engine/native_smoke.clj
	$(GLOAT) .cache/gloat-src/snakeyaml_engine/*.clj -f -o $@

bench-native: .cache/native-benchmark
	.cache/native-benchmark

.cache/native-benchmark: \
  bench/snakeyaml_engine/benchmark.cljc \
  bench/snakeyaml_engine/cases.cljc \
  $(wildcard src/snakeyaml_engine/*.cljc) \
  $(GLOAT)
	rm -rf -- .cache/gloat-bench-src
	mkdir -p .cache/gloat-bench-src/snakeyaml_engine
	for file in src/snakeyaml_engine/*.cljc; do \
	  name=$$(basename "$$file" .cljc); \
	  cp "$$file" ".cache/gloat-bench-src/snakeyaml_engine/$$name.clj"; \
	done
	cp bench/snakeyaml_engine/cases.cljc \
	  .cache/gloat-bench-src/snakeyaml_engine/cases.clj
	cp bench/snakeyaml_engine/benchmark.cljc \
	  .cache/gloat-bench-src/snakeyaml_engine/benchmark.clj
	$(GLOAT) .cache/gloat-bench-src/snakeyaml_engine/*.clj -f -o $@

$(YAMLSCRIPT_NATIVE_OVERLAY)/.ready:
	rm -rf -- '$(YAMLSCRIPT_NATIVE_DIR)'
	mkdir -p '$(YAMLSCRIPT_NATIVE_OVERLAY)'
	git -C '$(YAMLSCRIPT_DIR)' archive '$(YAMLSCRIPT_COMMIT)' | \
	  tar -x -C '$(YAMLSCRIPT_NATIVE_OVERLAY)'
	touch '$@'

$(YAMLSCRIPT_NATIVE_JAVA): $(YAMLSCRIPT_NATIVE_OVERLAY)/.ready
	$(MAKE) -C '$(YAMLSCRIPT_NATIVE_OVERLAY)/ys' \
	  PROPER-BUILD-ENV=1 build
	version=$$(awk '/^version:/ {print $$2}' \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/Meta'); \
	cp '$(YAMLSCRIPT_NATIVE_OVERLAY)/ys/bin/ys-'"$$version" '$@'

$(YAMLSCRIPT_NATIVE_CLJ): $(YAMLSCRIPT_NATIVE_JAVA) \
  integration/yamlscript/parser.clj \
  $(wildcard src/snakeyaml_engine/*.cljc)
	mkdir -p '$(YAMLSCRIPT_NATIVE_OVERLAY)/core/src/snakeyaml_engine'
	cp integration/yamlscript/parser.clj \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/core/src/yamlscript/parser.clj'
	cp src/snakeyaml_engine/*.cljc \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/core/src/snakeyaml_engine/'
	version=$$(awk '/^version:/ {print $$2}' \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/Meta'); \
	rm -f -- \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/ys/bin/ys-'"$$version" \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/ys/bin/ys-0' \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/ys/bin/ys'; \
	rm -rf -- \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/core/target' \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/ys/target' \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/.cache/.local/home/.m2/repository/yamlscript/core'; \
	$(MAKE) -C '$(YAMLSCRIPT_NATIVE_OVERLAY)/ys' \
	  PROPER-BUILD-ENV=1 build; \
	cp '$(YAMLSCRIPT_NATIVE_OVERLAY)/ys/bin/ys-'"$$version" '$@'

bench-yamlscript-native: $(YAMLSCRIPT_NATIVE_JAVA) $(YAMLSCRIPT_NATIVE_CLJ)
	mkdir -p '$(YAMLSCRIPT_NATIVE_DIR)'
	{ printf '%s\n' 'benchmark:'; \
	  for n in $$(seq 1 120); do \
	    printf '  item-%s: [one, two, three, {nested: value-%s}]\n' \
	      "$$n" "$$n"; \
	  done; \
	} > '$(YAMLSCRIPT_NATIVE_DIR)/input.yaml'
	bash bench/yamlscript_native.sh \
	  '$(abspath $(YAMLSCRIPT_NATIVE_JAVA))' \
	  '$(abspath $(YAMLSCRIPT_NATIVE_CLJ))' \
	  '$(abspath $(YAMLSCRIPT_NATIVE_DIR)/input.yaml)' | \
	  tee '$(YAMLSCRIPT_NATIVE_DIR)/results.tsv'
	{ \
	  printf 'snakeyaml-engine-commit=%s\n' '$(SNAKEYAML_COMMIT)'; \
	  printf 'yamlscript-commit=%s\n' '$(YAMLSCRIPT_COMMIT)'; \
	  '$(YAMLSCRIPT_NATIVE_OVERLAY)/.cache/.local/graalvm-jdk-25/bin/native-image' \
	    --version | head -1; \
	  uname -a; \
	  wc -c '$(YAMLSCRIPT_NATIVE_DIR)/input.yaml'; \
	  sha256sum '$(YAMLSCRIPT_NATIVE_JAVA)' '$(YAMLSCRIPT_NATIVE_CLJ)'; \
	  wc -c '$(YAMLSCRIPT_NATIVE_JAVA)' '$(YAMLSCRIPT_NATIVE_CLJ)'; \
	} > '$(YAMLSCRIPT_NATIVE_DIR)/metadata.txt'
