# Portable runtime layer, step 1 (let-go) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every runtime-specific call in Attractor goes through `attractor.rt.*` fronts, implemented for let-go (and portably where possible), pinned by a conformance suite and a lint, with the let-go suite green after every task.

**Architecture:** One front namespace per capability (`src/attractor/rt/<cap>.cljc`) selects its implementation with a single reader conditional: a plain-Clojure default in `attractor.rt.impl.portable.<cap>` and, where the host is needed, `attractor.rt.impl.lg.<cap>`. Application code requires only fronts. Behaviour is pinned by `test/conformance/*_test.cljc`, which later dialects run unchanged.

**Tech Stack:** let-go at the pinned revision `50786343e551` (`lgx.edn` `:lg-version "0.0.0-20261005155811-50786343e551"`), lgx 0.3.2, `clojure.test`.

**Spec:** `docs/superpowers/specs/2026-12-16-portable-runtime-layer-design.md`

**Scope:** design step 1 only. Steps 2 (rename to `.cljc`), 3 (JVM with `deps.edn`), 4 (jolt) and 5 (jank) get their own plans after this lands.

## Global Constraints

- Feature-key clause order in every front: `:lg`, `:jolt`, `:jank`, `:clj`, `:default`. In this plan only `:lg` and `:default` clauses are written.
- `:default` may name only an `attractor.rt.impl.portable.*` namespace. A capability with no portable implementation has no `:default` clause.
- `impl.portable` namespaces: no reader conditionals, no host interop, no require of a host namespace (`os io json http net async bencode hash math term syscall`), no `clojure.core` let-go extras (`sleep`, `scope-*`, `read-bytes`, `bytes`, `base64-*`, `now`).
- Reader conditionals appear only in fronts directly under `src/attractor/rt/`.
- Fronts keep today's names and return shapes; call sites change their require and alias, not their logic.
- No behaviour change on let-go except where a task says so. The catch migration uses catch-everything (`:all`) only.
- Every task ends with the full suite green on the pinned runtime: `lgx test` exits 0.
- Mechanical rewrites of call sites use the codemod from Task 3, never hand edits across files.
- Commits use Conventional Commits; no attribution trailer.
- Portability debt outside `src/attractor/rt/` (host-namespace requires, raw catch-alls, let-go core extras) is reported by `lgx portability-report`, never a test failure (spec: "Portability debt is reported, not enforced"). Only the layout checks and the selection test fail a run.
- Verified before writing this plan (pinned let-go): `lgx test` discovers `test/conformance/*_test.cljc` as `conformance.*` namespaces, and a macro rewriting `(catch :all e …)`/`(catch :errors e …)` to `Object`/`Throwable` works with `finally`.

## Review Focus

1. A front that loads on let-go but selected the wrong implementation (for example portable where let-go's native is needed for cancellation): expected to fail the implementation-selection conformance test (Task 2).
2. A rewritten `(try … (catch Object e …) (finally …))` keeps its `finally`, multiple catch clauses and clause order: pinned by `try-keeps-finally-and-clause-order` (Task 4).
3. Cancellation through the new fronts: a cancelled `rt.scope/sleep` still throws `Cancelled`, and `:all` still catches it, `:errors` does not: pinned in Task 4 and Task 9.
4. Byte/string confusion at `rt.io/read-bytes` and `rt.text/utf8-bytes` with non-ASCII input (`"héllo"` is 6 bytes): pinned in Task 5 and Task 8.
5. A codemod that leaves a dangling alias or an unused host require in a migrated namespace: caught by the host-require lint (Task 2), run after every migration task.

---

### Task 1: Test discovery includes `.cljc` and `test/conformance`

**Files:**
- Create: `test/harness/discovery.cljc`
- Modify: `test/runner.lg` (`all-test-namespaces`), `test/runners.sh`
- Test: `test/attractor/harness_discovery_test.lg`

**Interfaces:**
- Produces: `harness.discovery/test-namespace [relative-path] -> string-or-nil` (path relative to `test/`; nil unless it ends in `_test.lg` or `_test.cljc`), `harness.discovery/test-namespaces [relative-paths] -> sorted vector of strings`.

- [ ] **Step 1: Write the failing test**

```clojure
(deftest maps-lg-and-cljc-test-files-to-namespaces
  (is (= "attractor.providers-test" (discovery/test-namespace "attractor/providers_test.lg")))
  (is (= "conformance.fs-test" (discovery/test-namespace "conformance/fs_test.cljc")))
  (is (nil? (discovery/test-namespace "attractor/helpers.lg")))
  (is (nil? (discovery/test-namespace "fixtures/claude_worker.lg")))
  (is (= ["attractor.a-test" "conformance.b-test"]
         (discovery/test-namespaces ["conformance/b_test.cljc" "attractor/a_test.lg" "attractor/x.lg"]))))
```

- [ ] **Step 2: Run it to verify it fails**

Run: `lgx test-ns attractor.harness-discovery-test`
Expected: FAIL, namespace `harness.discovery` not found.

- [ ] **Step 3: Implement `test-namespace` and `test-namespaces` in `test/harness/discovery.cljc`**

Plain Clojure (it must run on every dialect later). Only paths under `attractor/` and `conformance/` qualify.

- [ ] **Step 4: Use it in `test/runner.lg` and `test/runners.sh`**

`all-test-namespaces` lists `test/attractor` and `test/conformance` (both may be missing; treat missing as empty) and maps through `test-namespaces`. `runners.sh` loops over `test/attractor/*_test.lg test/attractor/*_test.cljc test/conformance/*_test.cljc` (skipping unmatched globs) and derives the namespace the same way.

- [ ] **Step 5: Run the test, then the per-namespace runner**

Run: `lgx test-ns attractor.harness-discovery-test` → PASS. Run: `lgx runners` → every line `:error 0, :fail 0`, exit 0.

- [ ] **Step 6: Commit** — `test(harness): discover .cljc and conformance test namespaces`

---

### Task 2: Dialect front, implementation selection and the layout lint

**Files:**
- Create: `src/attractor/rt/dialect.cljc`, `test/conformance/layout_lint_test.cljc`, `test/conformance/selection_test.cljc`
- Test: the two conformance files

**Interfaces:**
- Produces: `attractor.rt.dialect/current -> keyword` (`:lg` here; `#?(:lg :lg :jolt :jolt :jank :jank :clj :clj)`, no `:default`).
- Produces the front convention every later task follows: each front defines `(def implementation <kw>)` re-exported from its impl namespace's `(def id :portable)` or `(def id :lg)`.
- Produces: `conformance.layout-lint-test/fronts` registry: a vector of front namespace symbols each later task appends to.

- [ ] **Step 1: Write the failing tests**

`selection_test.cljc`:
```clojure
(deftest each-front-selected-portable-or-this-dialect
  (doseq [front lint/fronts]
    (require front)
    (is (contains? #{:portable dialect/current} @(ns-resolve front 'implementation)) (str front))))
```
`layout_lint_test.cljc` reads files through a minimal `rt.fs` front this task creates (`ls-tree`, `slurp`; Task 6 completes it):
```clojure
(deftest reader-conditionals-only-in-fronts)        ; every "#?" occurs only in src/attractor/rt/*.cljc (not impl/)
(deftest front-clauses-ordered-and-known)           ; keys ⊆ #{:lg :jolt :jank :clj :default}, in that order
(deftest default-clause-names-only-portable)        ; :default target ns starts with attractor.rt.impl.portable.
(deftest portable-impls-are-host-free)              ; impl/portable: no "#?", no host ns require, no `Foo/bar` with capitalised Foo, no `(.method`
(deftest app-code-requires-no-host-namespaces)      ; outside src/attractor/rt: no require of os io json http net async bencode hash math term syscall
```
The last test carries an allowlist `pending-host-requires` (namespace → set of host namespaces still required) seeded with today's state; each migration task removes its entries. The test fails if an entry is missing (new host use) or stale (already migrated).

- [ ] **Step 2: Run them to verify they fail**

Run: `lgx test test/conformance/layout_lint_test.cljc` → FAIL (`attractor.rt.dialect` missing).

- [ ] **Step 3: Implement `rt.dialect`, a minimal `rt.fs` front with `ls-tree [dir] -> seq of relative file paths` and `slurp [path] -> string` (impl `attractor.rt.impl.lg.fs`, id `:lg`), and the lint**

The lint parses files as text with regexes; it does not need a reader.

- [ ] **Step 4: Seed `pending-host-requires`**

Generate it once from the tree (the lint's own scan, printed), paste it in sorted. It lists about 190 namespaces.

- [ ] **Step 5: Run conformance and the full suite** — `lgx test test/conformance/selection_test.cljc` PASS; `lgx test` exit 0.

- [ ] **Step 6: Commit** — `feat(rt): dialect front, implementation selection test and layout lint`

---

### Task 3: Codemod tool

**Files:** none in the repo (the tool lives in the toolsmith catalog).

- [ ] **Step 1: Request the tool from the toolsmith agent** (`subagent_type` `toolsmith:toolsmith`, foreground). Brief:
  - do: rewrite Clojure-dialect source files (`.lg`, `.cljc`) structurally, preserving formatting and comments; two modes: (a) `qualify`: given an EDN mapping `{old-alias-ns/sym new-front-ns/sym}` and the alias each file uses for the old namespace, rewrite call sites, add the front to `:require` with a chosen alias, and drop the old require when no use remains; (b) `catch`: rewrite `(try … (catch Object e …) …)` to `(err/try* … (catch :all e …) …)` and `(thrown? Object body)` to `(err/thrown-any? body)`, adding `[attractor.rt.error :as err]` to `:require`.
  - io: file or directory paths in, files rewritten in place, a summary of files and sites changed on stdout, `--dry-run` prints a unified diff.
  - example: `cljmod qualify --map rt-fs.edn src test`; `cljmod catch --dry-run src/attractor/llm.lg`.
  - closest: none in the catalog (checked for clojure, codemod, rewrite, sexpr).
- [ ] **Step 2: Verify on a copy:** run `catch --dry-run` on `src/attractor/operation_owner.lg` and check the diff changes only catch clauses and the require.

---

### Task 4: `rt.error` — catch-everything and catch-errors

**Files:**
- Create: `src/attractor/rt/error.cljc`, `src/attractor/rt/impl/lg/error.cljc`
- Modify: every file with `(catch Object` or `(thrown? Object` (804 and 16 sites)
- Test: `test/conformance/error_test.cljc`

**Interfaces:**
- Produces: macro `attractor.rt.error/try*` — same shape as `try`, but catch clauses take `:all` or `:errors` in place of a class (class clauses such as `ExceptionInfo` pass through unchanged); `finally` unchanged. On let-go `:all` → `Object`, `:errors` → `Throwable`.
- Produces: `attractor.rt.error/thrown-any? [f] -> boolean` (f a thunk; true if calling it throws anything) for tests, and `attractor.rt.error/cancelled? [x] -> boolean`.

- [ ] **Step 1: Write the failing tests**

```clojure
(deftest all-catches-ex-info-with-data
  (is (= {:a 1} (err/try* (throw (ex-info "x" {:a 1})) (catch :all e (ex-data e))))))
(deftest try-keeps-finally-and-clause-order
  (let [log (atom [])]
    (is (= :info (err/try* (throw (ex-info "x" {}))
                           (catch ExceptionInfo _ :info)
                           (catch :all _ :all)
                           (finally (swap! log conj :finally)))))
    (is (= [:finally] @log))))
(deftest thrown-any-detects-any-throw
  (is (err/thrown-any? #(throw (ex-info "x" {}))))
  (is (not (err/thrown-any? #(+ 1 2)))))
```
(How `:all` and `:errors` treat cancellation is pinned in Task 9, which owns the scope front.)

- [ ] **Step 2: Run to verify failure** — `lgx test test/conformance/error_test.cljc` → FAIL (namespace missing).
- [ ] **Step 3: Implement the front and `impl.lg.error`** (the clause rewrite is a macro in the impl; the front re-exports it with `(defmacro try* [& forms] …)` delegating to the impl's rewrite fn).
- [ ] **Step 4: Run the conformance test** → PASS.
- [ ] **Step 5: Migrate** — `cljmod catch src test bench`; then `grep -rn '(catch Object\|(thrown? Object' src test bench` prints nothing.
- [ ] **Step 6: Full suite** — `lgx test` exit 0; add `attractor.rt.error` to the lint's `fronts`.
- [ ] **Step 7: Commit** — `refactor(rt): route catch-alls through rt.error/try* (:all)`

---

### Task 5: `rt.text` and `rt.math`

**Files:**
- Create: `src/attractor/rt/text.cljc`, `src/attractor/rt/impl/lg/text.cljc`, `src/attractor/rt/impl/portable/text.cljc`, `src/attractor/rt/math.cljc`, `src/attractor/rt/impl/lg/math.cljc`
- Modify: callers of `bytes` (47), `base64-encode/decode` (19), `now` (3, `llm.lg` `http-date-delay` and `retry_after_contract_test.lg`), `hash/sha256` (32), `math/*` (6)
- Test: `test/conformance/text_test.cljc`, `test/conformance/math_test.cljc`

**Interfaces:**
- Produces (`rt.text`): `utf8-bytes [s-or-bytes] -> byte array` (a byte array passes through), `base64-encode [bytes-or-string] -> string`, `base64-decode [string] -> byte array`, `sha256-hex [string] -> lowercase hex string of its UTF-8 bytes`, `now-ms [] -> long`, `nanotime [] -> long`, `parse-http-date [string] -> epoch-ms or nil` (RFC 7231 IMF-fixdate).
- Produces (`rt.math`): `pow [x y]`, `floor [x]`, `random [] -> double in [0,1)`.
- Portable: `base64-*`, `parse-http-date`. let-go: `utf8-bytes`, `sha256-hex`, `now-ms`, `nanotime`, math.

- [ ] **Step 1: Failing tests**

```clojure
(deftest utf8-bytes-counts-bytes-not-chars (is (= 6 (count (text/utf8-bytes "héllo")))))
(deftest base64-round-trips-and-matches-rfc4648
  (is (= "aMOpbGxv" (text/base64-encode "héllo")))
  (is (= "héllo" (String. ... ))))   ; compare via (text/utf8-bytes "héllo") = (vec (text/base64-decode "aMOpbGxv"))
(deftest sha256-of-abc
  (is (= "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" (text/sha256-hex "abc"))))
(deftest parses-imf-fixdate
  (is (= 784111777000 (text/parse-http-date "Sun, 06 Nov 1994 08:49:37 GMT")))
  (is (nil? (text/parse-http-date "not a date"))))
```
(Write the base64 assertion as `(= (vec (text/utf8-bytes "héllo")) (vec (text/base64-decode "aMOpbGxv")))`.)

- [ ] **Step 2: Run to verify failure.**
- [ ] **Step 3: Implement fronts and impls;** replace the Go `time.Time` calls in `llm.lg` `http-date-delay` with `parse-http-date` and `now-ms`, keeping its existing tests (`retry_after_contract_test.lg`) green after their `.Sub`/`.Add` calls move to `now-ms` arithmetic.
- [ ] **Step 4: Migrate callers** with `cljmod qualify` (bare `bytes`, `base64-*`, `now` become `text/…`; `hash/sha256` → `text/sha256-hex`; `math/x` → `math/x` on the new front). Remove `hash` and `math` from `pending-host-requires`.
- [ ] **Step 5: Run conformance and full suite;** add both fronts to `fronts`.
- [ ] **Step 6: Commit** — `refactor(rt): text and math fronts replace let-go-only helpers`

---

### Task 5b: Portability report replaces the host-require gate

Added 2026-12-16 after the spec decision "Portability debt is reported, not enforced": code written for let-go alone, such as freehand, must stay green.

**Files:**
- Create: `test/harness/portability.cljc` (the scan), `test/harness/portability_report.lg` (CLI entry), `test/conformance/portability_test.cljc`
- Modify: `test/conformance/layout_lint_test.cljc` (remove `app-code-requires-no-host-namespaces` and `pending-host-requires`; keep every other check), `lgx.edn` (task `portability-report`)

**Interfaces:**
- Produces: `harness.portability/scan [files] -> {ns-sym {:host-requires #{sym} :raw-catches n :core-extras #{sym}}}` over `{:path :text}` maps, using the layout lint's existing stripping and ns-form helpers (move shared helpers into `test/harness/portability.cljc` and have the lint require them; no duplication).
- Produces: `lgx portability-report [--edn]` prints the debt for `src/` outside `src/attractor/rt/`, grouped by namespace then kind, with totals; `--edn` prints the map. Exit 0 whatever it finds.

- [ ] **Step 1: Failing tests** in `portability_test.cljc`: `scan` on strings finds a host require behind a header, counts `(catch Object` and `(thrown? Object`, and lists a bare `sleep` call; an `rt/` path is excluded by the report's file selection; a file with none of these yields no entry.
- [ ] **Step 2: Run to verify failure.**
- [ ] **Step 3: Implement** the scan and the report; remove the gate from the lint.
- [ ] **Step 4: Verify** — `lgx test test/conformance/` passes; `lgx portability-report` lists today's debt (the 58 namespaces the gate listed, with their host namespaces) and exits 0.
- [ ] **Step 5: Full suite** — `lgx test` exit 0.
- [ ] **Step 6: Commit** — `test(rt): report portability debt instead of failing on it`

---

### Task 6: `rt.fs` (complete) and `rt.env`

**Files:**
- Modify: `src/attractor/rt/fs.cljc`, `src/attractor/rt/impl/lg/fs.cljc`; call sites of `io/slurp io/spit io/file-exists? io/mkdir io/delete-file os/stat os/ls os/rename os/canonical-path os/temp-dir os/os-name os/arch os/hostname os/cwd` and `execution.lg` `numeric-modification-time`
- Create: `src/attractor/rt/env.cljc`, `src/attractor/rt/impl/lg/env.cljc`, `src/attractor/rt/impl/portable/env.cljc`
- Test: `test/conformance/fs_test.cljc`, `test/conformance/env_test.cljc`

**Interfaces:**
- Produces (`rt.fs`): `slurp`, `spit [path s & {:keys [append]}]`, `exists?`, `mkdirs`, `delete`, `rename [from to]`, `ls [dir] -> vector of names`, `ls-tree`, `canonical-path`, `temp-dir`, `stat [path] -> nil or {:name :size :dir? :mtime-ns}`, `os-name`, `arch`, `hostname`.
- Produces (`rt.env`): `getenv [name] -> string or nil`, `setenv! [name value]` (overlay: later `getenv` and child processes see it; the real process env is not mutated), `env-overlay [] -> map`, `cwd [] -> string`.
- `:mtime-ns` is an integer (epoch nanoseconds). On let-go it is derived from the epoch seconds of `/usr/bin/stat` plus the fractional part of `os/stat`'s `:mod-time` string; `native-glob` then sorts on `:mtime-ns` alone and `numeric-modification-time` is deleted.

- [ ] **Step 1: Failing tests** — `stat-mtime-orders-sub-second` (two files `touch -d 2026-01-01T00:00:00.100` / `.120`; `(< (:mtime-ns a) (:mtime-ns b))`, difference 20000000); `stat-missing-is-nil`; `spit-append-appends`; `ls-returns-names`; `setenv-overlay-visible-to-getenv-not-process` (`setenv!` then `getenv` returns it; `(rt.proc/sh "/usr/bin/env")` output contains it once Task 7 lands, until then only the getenv assertion).
- [ ] **Step 2: Verify failure.**
- [ ] **Step 3: Implement;** rewire `native-glob` to `:mtime-ns`. The existing glob tests in `test/attractor/execution_test.lg` must stay green.
- [ ] **Step 4: Migrate callers** (`cljmod qualify` with the `os/`→`fs/`/`env/` and `io/`→`fs/` maps); move `dotenv.lg`'s `os/setenv` to `env/setenv!` and every `os/getenv` to `env/getenv`.
- [ ] **Step 5: Conformance + full suite;** update `fronts`; `lgx portability-report` no longer lists the migrated host namespaces for the migrated files.
- [ ] **Step 6: Commit** — `refactor(rt): fs and env fronts; numeric mtime for glob ordering`

---

### Task 7: `rt.proc`

**Files:**
- Create: `src/attractor/rt/proc.cljc`, `src/attractor/rt/impl/lg/proc.cljc`
- Modify: `os/sh` (~60), `os/exec`/`os/with-stdin`/`.Output` (`auth.lg:83-87,147-153`), `os/exit` (~65, `cli.lg`), `syscall/getpid` (`conversations.lg:93`)
- Test: `test/conformance/proc_test.cljc`

**Interfaces:**
- Produces: `sh [& args]` and `sh [opts & args]` where opts is a map `{:dir :env :in}` → `{:exit :out :err}`, never throwing on non-zero exit, throwing `ex-info` with `:category :process-start-failed` if the program cannot start; `exit [code]`; `pid [] -> long`. On let-go, `:dir` `:env` `:in` are implemented by wrapping in `/bin/sh -c` with a quoted script (`attractor.http-fixture/quote-shell` exists for quoting); `:env` merges `rt.env/env-overlay`.

- [ ] **Step 1: Failing tests** — `sh-returns-exit-out-err` (`(proc/sh "/bin/sh" "-c" "echo hi; echo err >&2; exit 3")` → `{:exit 3 :out "hi\n" :err "err\n"}`); `sh-dir-env-in` (`{:dir "/tmp" :env {"X" "1"} :in "abc"}` with `pwd; echo $X; cat`); `sh-start-failure-category`; `pid-is-positive`.
- [ ] **Step 2–4:** verify failure, implement, migrate (`auth.lg` drops `os/exec` + `.Output` for `proc/sh` with `:in`).
- [ ] **Step 5: Conformance + full suite;** update `fronts`; `lgx portability-report` no longer lists the migrated host namespaces for the migrated files.
- [ ] **Step 6: Commit** — `refactor(rt): proc front for subprocesses`

---

### Task 8: `rt.io` and `rt.json`

**Files:**
- Create: `src/attractor/rt/io.cljc`, `src/attractor/rt/impl/lg/io.cljc`, `src/attractor/rt/json.cljc`, `src/attractor/rt/impl/lg/json.cljc`
- Modify: `io/open io/close! io/write! io/flush io/line-seq io/close io/buffer io/buffer-str io/encode io/decode`, `core/read-bytes`, `core/read-line`, `(.Write buffer …)` (`auth.lg:423`, `codex/framing.lg:46`); `json/read-json` (44) and `json/write-json` (44)
- Test: `test/conformance/io_test.cljc`, `test/conformance/json_test.cljc`

**Interfaces:**
- Produces (`rt.io`): `open [path mode]` (`:read :write :append :rw`), `read-bytes [stream n] -> byte array or nil when none available yet`, `write! [stream bytes-or-string]`, `flush [stream]`, `close! [stream]`, `line-seq [reader]`, `read-line [] -> string or nil`, `byte-buffer [] / buffer-write! [buf bytes] / buffer-string [buf]`, `url-encode [s]`, `base64-url-decode`. **`read-bytes` returns a byte array**, not let-go's raw-byte string; the two callers (`agents/claude.lg:85,105`, `codex/transport.lg:44`) drop their `(bytes chunk)` conversion.
- Produces (`rt.json`): `read [s & {:keys [keywords?]}]`, `write [x]`, with the contract settled in Step 1 from call sites and pinned by tests: at minimum string keys by default, `:keywords? true` keywordizes, integers read exactly, writing string-keyed maps works (removing the keywordize-before-write workaround in `codex/transport.lg:23-29`), and whether `1.0` reads as `1` matches today's let-go behaviour.

- [ ] **Step 1: Audit `json/` call sites, write the contract into the `rt.json` docstring, and the failing tests** — `read-bytes-returns-bytes-utf8` (file containing `"héllo"` → 6 bytes; at EOF of a non-growing file returns nil); `buffer-collects-bytes`; `json-string-keys-default`, `json-keywords-option`, `json-big-int-exact` (`"12345678901234567890"`), `json-writes-string-keys`, `json-whole-float` (pins today's let-go result for `"1.0"`).
- [ ] **Step 2–4:** verify failure, implement, migrate.
- [ ] **Step 5: Conformance + full suite;** update `fronts`; `lgx portability-report` no longer lists the migrated host namespaces for the migrated files.
- [ ] **Step 6: Commit** — `refactor(rt): io and json fronts`

---

### Task 9: `rt.scope` and `rt.wait`

**Files:**
- Create: `src/attractor/rt/scope.cljc`, `src/attractor/rt/impl/lg/scope.cljc`, `src/attractor/rt/wait.cljc`, `src/attractor/rt/impl/lg/wait.cljc`
- Modify: `core/scope-open|close!|cancelled?|live` (22 sites), `core/sleep` (165) and bare `sleep` (45), `core/future` (157), `bound-fn*` uses, `(catch Cancelled` (5), `async/*` (64), timed `deref` (720 matches; only the 3-argument form moves)
- Modify: the stale comment in `operation_owner.lg` `checked` ("return early and silently") to say cancelled waits throw `Cancelled`
- Test: `test/conformance/scope_test.cljc`, `test/conformance/wait_test.cljc`

**Interfaces:**
- Produces (`rt.scope`): `open [] -> scope`, `close! [scope timeout-ms]` (0 waits indefinitely), `live [scope] -> long`, `cancelled? [] -> boolean`, `sleep [ms]`, macro `future [& body]`, `bound-fn* [f]`, `Cancelled` usable as a catch class symbol via `(err/try* … (catch :cancelled e …))` — add `:cancelled` to `try*`'s clause keywords (let-go: `Cancelled`).
- Produces (`rt.wait`): `deref [ref timeout-ms default]` (ignores the caller's cancellation), `chan [n]`, `offer! [ch v]`, `poll! [ch]`, `alts! [chs]`, `timeout [ms]`, `close! [ch]`.
- let-go implementations pass through to the natives.

- [ ] **Step 1: Failing contract tests** (design "Scope contract" items 1–6):
  - `future-inherits-ambient-scope` (a future spawned inside `open` is cancelled by `close!`; its sleep throws `Cancelled`)
  - `close-cancels-descendants-and-joins` (`live` is 0 after `close!` returns; a grandchild future observed cancellation)
  - `cancelled-is-sticky` (`cancelled?` true on repeated reads after cancel)
  - `sleep-throws-cancelled` (`(catch :cancelled e :cancelled)` wins)
  - `timed-deref-ignores-caller-cancellation` (a cancelled caller's `(wait/deref p 100 :timeout)` blocks ~100 ms and returns `:timeout`, it does not return immediately)
  - `alts-wakes-on-value-and-timeout`
  - `all-catches-cancellation-errors-does-not`: a future sleeps 2000 ms inside `(err/try* … (catch <clause> _ <clause>))` wrapped in an outer `(catch :all _ :propagated)`; the scope is closed after 50 ms; `:all` yields `:all`, `:errors` yields `:propagated` (verified on pinned let-go: `Object` catches `Cancelled`, `Throwable` does not)
- [ ] **Step 2–4:** verify failure, implement, migrate (`core/future` → `scope/future` everywhere so conveyance is uniform).
- [ ] **Step 5: Conformance + full suite;** update `fronts`; `lgx portability-report` no longer lists `async` for migrated files. Grep `core/scope-\|core/sleep\|core/future\|(sleep ` in `src` → nothing.
- [ ] **Step 6: Commit** — `refactor(rt): scope and wait fronts own concurrency and cancellation`

---

### Task 10: `rt.http` (client)

**Files:**
- Create: `src/attractor/rt/http.cljc`, `src/attractor/rt/impl/lg/http.cljc`
- Modify: `http/request` sites (`llm.lg` ×13, `mcp.lg`, `mcp_client.lg`, `context_discovery.lg`, `cli.lg:937`); `llm.lg:41-64` error classification
- Test: `test/conformance/http_test.cljc` (serves from `test/fixtures/context_discovery_server.lg` or a server started through Task 11's front once it exists; until then the existing fixture)

**Interfaces:**
- Produces: `request [opts] -> {:status :headers :body}` with today's options (`:method :url :headers :body :timeout {:connect :request :stream_read} :as :stream`); with `:as :stream`, `:body` is a closeable reader registered with the current scope. Timeouts and cancellation throw `ex-info` with `:category` one of `:http-connect-timeout :http-request-timeout :http-stream-read-timeout :http-cancelled`; `llm.lg` classifies on `:category` instead of message text.

- [ ] **Step 1: Failing tests** — `request-returns-status-headers-body`; `stream-body-reads-lines`; `request-timeout-category`; `cancelled-scope-aborts-request` (`:http-cancelled` within 500 ms of `close!`).
- [ ] **Step 2–4:** verify failure, implement (the let-go impl maps Go error strings to categories in one place), migrate.
- [ ] **Step 5: Conformance + full suite;** update `fronts`; `lgx portability-report` no longer lists the migrated host namespaces for the migrated files.
- [ ] **Step 6: Commit** — `refactor(rt): http client front with typed errors`

---

### Task 11: `rt.http-server`

**Files:**
- Create: `src/attractor/rt/http_server.cljc`, `src/attractor/rt/impl/lg/http_server.cljc`
- Modify: `server.lg:367`, `cli.lg:668,680`, the SSE stream in `server.lg:250-266`
- Test: `test/conformance/http_server_test.cljc`

**Interfaces:**
- Produces: `start! [handler {:keys [host port]}] -> {:port long :stop! (fn [])}`. On let-go `:port` is required (the native does not report a bound port); the server runs in an `rt.scope/future` under its own scope and `stop!` closes that scope. Request map: keyword `:request-method`, `:uri`, `:query-string`, string `:body`, lower-case header keys. A lazy-seq or channel body is streamed with a flush per element.

- [ ] **Step 1: Failing tests** — `serves-ring-response`; `streams-lazy-seq-per-element` (client reads the first SSE event before the seq's second element is realised); `stop-releases-port` (a second `start!` on the same port succeeds after `stop!`).
- [ ] **Step 2–4:** verify failure, implement, migrate (`cli.lg` callers keep blocking by derefing a promise the handle never delivers until `stop!`).
- [ ] **Step 5: Conformance + full suite;** update `fronts`; `lgx portability-report` no longer lists the migrated host namespaces for the migrated files.
- [ ] **Step 6: Commit** — `refactor(rt): http server front with explicit lifecycle`

---

### Task 12: `rt.net` (TCP and bencode) and `rt.term`

**Files:**
- Create: `src/attractor/rt/net.cljc`, `src/attractor/rt/impl/lg/net.cljc`, `src/attractor/rt/impl/portable/bencode.cljc`, `src/attractor/rt/term.cljc`, `src/attractor/rt/impl/lg/term.cljc`
- Modify: `auth.lg:422-533`, `nrepl_server.lg`, `nrepl_client.lg`, `console/line.lg:56`, `console/tui.lg:131-132`, `interviewer.lg:238`
- Test: `test/conformance/net_test.cljc`, `test/conformance/bencode_test.cljc`, `test/conformance/term_test.cljc`

**Interfaces:**
- Produces (`rt.net`): `listen [host port] -> server` (port 0 allowed if the native supports it, else required), `local-port [server]`, `accept [server]`, `dial [host port]`, `read! [conn n] -> byte array or nil at EOF`, `write! [conn bytes]`, `close! [x]` (closing unblocks a blocked `read!` on another thread), `bencode-read! [conn timeout-ms]`, `bencode-write! [conn value]`. Bencode encoding and decoding live in `impl.portable.bencode` over `read!`/`write!`; let-go's native `bencode/*` is no longer used.
- Produces (`rt.term`): `tty? []`, `size [] -> [cols rows]`, `write [s]`, `flush []`; tiny-tui keeps using let-go's `term` directly on let-go (its port is a later plan).

- [ ] **Step 1: Failing tests** — `bencode-round-trips` (`{"op" "eval" "n" 42 "l" [1 "a"]}`) and `bencode-rejects-truncated-input` (`:category :bencode-truncated`); `close-unblocks-read`; `term-size-is-pair-or-nil`.
- [ ] **Step 2–4:** verify failure, implement, migrate.
- [ ] **Step 5: Conformance + full suite;** update `fronts`; `lgx portability-report` no longer lists the migrated host namespaces for the migrated files.
- [ ] **Step 6: Commit** — `refactor(rt): net, bencode and term fronts`

---

### Task 13: `rt.eval` — portable subset for model-written code

**Files:**
- Create: `src/attractor/rt/eval.cljc`, `src/attractor/rt/impl/portable/eval_subset.cljc`, `src/attractor/rt/impl/lg/eval.cljc`
- Modify: `evaluator.lg` (`checkpoint-form`, lines 39-65; eval at 76 and 107), `hub.lg:121-137` (`eval-in-user-ns!`), the model-facing tool description that lists available namespaces
- Test: `test/conformance/eval_subset_test.cljc`

**Interfaces:**
- Produces (portable): `allowed-symbols -> set`, `check [form] -> nil or {:category :subset-violation :symbol sym :message string}`, `add-checkpoints [form check-sym] -> form` (inserts `(check-sym)` at every `recur`, `fn` entry and call head, on raw forms).
- Produces (front): `eval-subset [code-string env] -> value`, throwing `ex-info` with `:category :subset-violation` before evaluating anything that fails `check`.
- The allowlist: `clojure.core` without host interop forms, `eval`, `load-*`, `intern`, `alter-var-root`, `set!`, `*ns*`-touching fns; plus `clojure.string`, `clojure.set`; plus the fronts `attractor.rt.text` and `attractor.rt.json`. Macros are allowed only if their expansion stays inside the set; list them explicitly.

- [ ] **Step 1: Failing tests** — `rejects-host-interop` (`(.toString x)`, `(System/exit 0)`, `(os/sh "ls")` each → `:subset-violation` naming the symbol); `rejects-unlisted-core` (`eval`); `allows-subset-code` (`(reduce + (map inc [1 2 3]))` → 9); `checkpoints-make-loops-cancellable` (a `(loop [] (recur))` evaluated in a scope stops within 200 ms of `close!`).
- [ ] **Step 2–4:** verify failure, implement, rewire `evaluator.lg` and `hub.lg`; existing evaluator tests stay green except tests that exercised host access from model code, which change to expect `:subset-violation` (list each in the commit body).
- [ ] **Step 5: Conformance + full suite;** add to `fronts`.
- [ ] **Step 6: Commit** — `feat(rt): evaluate model-written code in the portable subset`

---

### Task 14: Close out step 1

**Files:**
- No file changes expected beyond fixes the steps reveal.

- [ ] **Step 1:** `lgx portability-report` lists no host-namespace use in migrated code; the remaining entries are tiny-tui-related `term` use in `console/tui.lg` and code that is not part of step 1's migration (for example freehand), each a todo for later plans.
- [ ] **Step 2:** `grep -rnE '\((os|io|json|http|net|async|bencode|hash|math|term|syscall)/' src --include='*.lg'` outside `src/attractor/rt/` → only `console/tui.lg`'s tiny-tui calls.
- [ ] **Step 3:** Full suite on the pinned runtime, `lgx test` exit 0; `lgx runners` all green.
- [ ] **Step 4: Commit** — `test(rt): host namespaces confined to the runtime layer`
