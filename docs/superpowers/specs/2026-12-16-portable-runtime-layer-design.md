# Portable runtime layer: Attractor on every Clojure dialect

Status: draft for approval (2026-12-16)

## Intent

Attractor runs only on let-go today, and let-go is still fringe. Attractor
should run on Clojure, not on one dialect: let-go, JVM Clojure, jolt
(Clojure compiled to Chez Scheme) and jank (native Clojure on LLVM,
being renamed ClojureNative), and whatever comes next.

Every dialect targets all of Attractor: agents and subprocesses, the HTTP
client and server, the terminal console, and evaluation of model-written
code. A dialect does not ship a subset. It either passes, or it reports a
generated todo list of exactly what is missing.

## Goals

- One body of application code, identical on every dialect.
- Runtime differences live only in a small portability layer.
- As few runtime-specific tests as possible: behaviour is pinned by one
  conformance suite that every dialect runs unchanged.
- Adding a dialect is a contained job: a new implementation directory plus
  one line per capability front.
- let-go keeps working, and its suite stays green, at every step of the
  migration.
- Model-written code is written in a portable subset, so the same tool code
  behaves the same on every dialect.

## Non-goals

- Performance parity between dialects.
- Dropping let-go or making the JVM the primary runtime.
- ClojureScript or other dialects not named here (the layer should not
  preclude them).
- New Attractor features. This is a portability change only.

## Anti-goals (it fails even if it technically works)

- Reader conditionals in application code outside `attractor.rt`.
- Tests that exist only for one dialect outside the layer's own
  implementation tests.
- A dialect silently running another dialect's implementation (see jolt and
  `:clj` below).
- Hand-maintained per-dialect status lists that drift from what the suite
  says.

## Constraints and verified facts

Verified in this session unless marked otherwise.

| Fact | Evidence |
|---|---|
| let-go loads `.cljc` and takes `#?(:lg …)`; reader conditionals also work in `.lg` files. | Probe on let-go 1.13.0. |
| let-go prefers `ns.lg` over `ns.clj`, and loads `.clj` when no `.lg` exists. | Probe. |
| JVM Clojure 1.12.8 loads `.cljc` with `:clj`, ignores `.lg`. | Probe. |
| JVM rejects `(catch Object e …)` at load (`VerifyError`). Attractor has 804 such sites (183 files). | Probe; count by grep. |
| JVM `(bytes "s")` throws `ClassCastException`; let-go returns UTF-8 bytes. | Probe. |
| JVM `(parse-double "Inf")` is nil. | Probe. |
| jolt's features are `#{:jolt :clj :default}`; first matching clause wins, so a `:clj` branch runs on jolt unless `:jolt` is listed first. jolt loads `ns.jolt`, then `.clj`, then `.cljc`. | jolt docs (not run locally). |
| jolt thread interruption is a no-op. | jolt docs. |
| jank (ClojureNative 0.1, LLVM/Clang 23.1) loads `.cljc` and takes `#?(:jank …)`. | Probe. |
| jank compiles C++ as C++20 (`-std=gnu++20`, JIT and AOT); visible only through C++ interop (`cpp/raw` + `cpp/<name>` gives `__cplusplus` = 202002). | Upstream CMake; probe. |
| jank has no `Throwable`; `catch :default` catches an `ex-info` but binds nil. | Probe. |
| jank plain `deref` of a `future` works; timed `deref` of a `future` printed nothing; timed `deref` of a delivered `promise` returned nil. | Probe. |
| jank `future` runs asynchronously and atoms are correct under contention (4 futures × 100,000 `swap!` = 400,000); plain promise `deref` works. jank has no `sleep`, no `clojure.core.async`, no `System/currentTimeMillis`. | Probe. |
| On pinned let-go (50786343e551), cancelling a scope makes a blocked `sleep` throw `Cancelled`; `(catch Object e …)` catches `Cancelled`; `(catch Throwable e …)` does not. So today's 804 catch-alls swallow cancellation, and code relies on the sticky `scope-cancelled?` instead. The comment in `operation_owner.lg` ("return early and silently") is stale. | Probe on the pinned runtime. |
| jank has no Clojure-level process, file, HTTP or JSON libraries; host access is C++ interop. HTTP should use libcurl. | jank docs; user decision. |
| jank's rename will change the feature key to `:cljn` and the extension to `.cljn`. | Third-party write-up; repo redirect to `clojurenative/clojurenative` confirmed. |

The hardest runtime dependency is let-go's ambient structured concurrency:
`scope-open`, `scope-close!` (cancel the subtree, then join it),
`scope-live`, sticky `scope-cancelled?`, and blocking natives (`sleep`,
channel ops, `http/request` and streamed bodies) that return early when
their scope is cancelled. `operation_owner.lg`, `hub.lg`, `handlers.lg`,
`fan_in_llm.lg`, `context_discovery.lg`, `agents/codex.lg` and
`evaluator.lg` are built on it. No other dialect has an equivalent, and
thread interruption is not a substitute: it is not sticky, it is a no-op on
jolt, and Attractor's catch-alls would swallow it.

## Approaches considered

Across all approaches, the user set one rule: anything that can be
written in plain Clojure without host interop is the default
implementation, shared by every dialect.

1. **Same-named file per dialect** (`scope.lg`, `scope.clj`, `scope.jolt`,
   `scope.jank`), chosen by each loader. Fewest call-site changes, but
   relies on loader precedence, which differs per dialect and is
   undocumented for jank; a wrong pick is silent (jolt would run the JVM
   file).
2. **Front namespace plus per-dialect implementation namespaces.** App code
   requires `attractor.rt.http`; one reader conditional per front selects
   `attractor.rt.impl.<dialect>.http`. Explicit, independent of loader
   order, contained when adding a dialect; costs one extra namespace per
   capability.
3. **Runtime object passed or bound dynamically** (`(rt/sh *runtime* …)`).
   Most testable and mixable, but every call site changes and every hot path
   pays an indirection.

**Chosen: 2**, by the user, for explicitness without rewriting call sites
and without depending on loader precedence.

## Design

### Layout

```
src/attractor/rt/<capability>.cljc          front: public API, docstrings, one #? to pick the impl
src/attractor/rt/impl/portable/<capability>.cljc  default: plain Clojure, no host interop
src/attractor/rt/impl/lg/<capability>.cljc  let-go implementation
src/attractor/rt/impl/clj/<capability>.cljc JVM implementation
src/attractor/rt/impl/jolt/<capability>.cljc
src/attractor/rt/impl/jank/<capability>.cljc
test/conformance/<capability>_test.cljc     shared behaviour tests, all dialects
test/conformance/known_failures/<dialect>.edn
```

A front looks like:

```clojure
(ns attractor.rt.http
  (:require #?(:lg   [attractor.rt.impl.lg.http :as impl]
               :jolt [attractor.rt.impl.jolt.http :as impl]
               :jank [attractor.rt.impl.jank.http :as impl]
               :clj  [attractor.rt.impl.clj.http :as impl])))

(defn request "…contract…" [opts] (impl/request opts))
```

**Portable default first.** If a capability, or a part of one, can be
written in plain Clojure without host interop (no `java.*`, Go natives or
C++), that plain-Clojure code is the default implementation, in
`impl.portable`, and every dialect uses it. A dialect gets its own
implementation only for what needs its host (processes, sockets, files,
HTTP transport, terminal) or where the portable version is not good enough
on that dialect, and then only for the functions that differ. Examples of
portable code: the scope module's token tree and registry (atoms and
promises), bencode and JSON encoding over a byte or character source, base64,
HTTP-date parsing, the subset checker and checkpoint rewriter, the
conformance runner and the known-failures bookkeeping. The host pieces
underneath them (blocking waits, raw byte I/O) are small host-specific
hooks.

A front whose capability has a complete portable implementation looks like:

```clojure
(ns attractor.rt.text
  (:require #?(:jank    [attractor.rt.impl.jank.text :as impl]  ; only if needed
               :default [attractor.rt.impl.portable.text :as impl])))
```

Rules:

- Clause order is fixed: `:lg`, `:jolt`, `:jank`, `:clj`, then `:default`.
  `:clj` comes after `:jolt` because jolt also matches `:clj`.
- `:default` may name only `impl.portable`. A capability with no portable
  implementation has no `:default` clause, so a dialect without its own
  implementation fails to load (a todo item), never falling through to
  another dialect's host code.
- `impl.portable` namespaces may not use host interop or reader
  conditionals; the lint checks this.
- A lint test (runs on every dialect) checks every `#?` in the tree: it
  appears only in fronts under `src/attractor/rt/` (and, if needed,
  `test/conformance/`), uses only the known feature keys, follows the
  clause order, and points `:default` only at `impl.portable`.
- When jank's key becomes `:cljn`, the change is a mechanical rename across
  the fronts, enforced by the same lint.
- A conformance test asserts, on each dialect, which implementation
  namespace each front selected, so a wrong feature key (which the lint
  cannot see) fails loudly.
- An implementation may delegate to another dialect's implementation (jolt
  may reuse `impl.clj` where its `java.*` emulation suffices), but only by
  explicit require in its own namespace, never by fallthrough.

### Capabilities

Each capability's API keeps the names and return shapes Attractor uses
today, so call sites change only their require. Where a portable default
exists, the let-go implementation overrides it only where let-go's native is
needed (for example scopes and blocking waits); elsewhere let-go uses the
portable code like everyone else.

| Front | Covers | Notes |
|---|---|---|
| `rt.scope` | `open`, `close!` (cancel subtree then join, timeout ms, 0 = wait), `live`, `cancelled?`, `sleep`, `future`, `bound-fn*`, the `Cancelled` condition | See "Scope contract". |
| `rt.wait` | timed `deref` on futures and promises; channels: `chan`, `offer!`, `poll!`, `alts!` with timeout, `close!` | Timed waits are broken on jank today, so they live here, not in app code. |
| `rt.error` | catch-everything and catch-errors forms; `cancelled?` predicate on caught values | catch-everything replaces the 804 `catch Object` sites. See "Errors". |
| `rt.proc` | `sh` returning `{:exit :out :err}` without throwing on non-zero; optional `{:dir :env :in}`; spawn with piped streams; kill | `execution.lg`'s bash wrapper keeps working unchanged on top of `sh`. |
| `rt.fs` | slurp, spit, exists?, mkdir (recursive), delete, rename, ls (names), canonical-path, temp-dir, stat with numeric mtime in nanoseconds | The numeric mtime removes the `stat` subprocess and the string tiebreak in `native-glob`. |
| `rt.io` | streams: open (read, write, append), read-bytes (nil when no data yet), write, flush, close; line reading over a stream | Bytes are byte arrays at this boundary, never strings. |
| `rt.http` | client `request` with `:method :url :headers :body :timeout {:connect :request :stream_read}` and `:as :stream`; typed timeout and cancel errors | Errors carry `:category` instead of Go message text. jank: libcurl. |
| `rt.http-server` | ring-style `serve` (request map with keyword `:request-method`, string body, lower-case header keys); streamed lazy-seq or channel bodies flushed per element and stopped on disconnect; returns a handle with the bound port and `stop!` | SSE depends on the per-element flush; the conformance suite tests it. |
| `rt.net` | TCP listen, accept, dial, read, write, close (close unblocks a blocked read), bencode read and write with timeout | For the hub and OAuth callback listener. |
| `rt.json` | read and write | Contract settled by the builder from call sites (see "Left to the builder"). |
| `rt.env` | getenv; an overlay for setenv; base working directory | No dialect may need to mutate its real process environment. |
| `rt.text` | utf8-bytes, base64 encode and decode, sha256 hex, now-ms, nanotime, HTTP-date parsing | Replaces let-go-only `bytes`, `base64-*`, `now`, Go `time.Time` interop. |
| `rt.term` | tty?, size, raw mode, key reading, write, flush | tiny-tui is ported onto this or replaced; the plain-line console only needs read-line. |
| `rt.eval` | read and eval of model-written code in a sandboxed namespace | See "Model-written code". |

### Scope contract

The scope module reproduces the behaviour Attractor relies on, using a
cooperative cancellation token every dialect can implement with an atom:

1. Ambient: a scope opened in a thread applies to work spawned from that
   thread through `rt.scope/future` (and `bound-fn*`), transitively.
   Implementations carry the current scope in a dynamic var conveyed to
   children.
2. `close!` cancels the scope and every descendant, then waits for all
   tasks registered under it (with timeout). `live` is the registered task
   count.
3. Cancellation is sticky: once cancelled, `cancelled?` stays true.
4. Blocking operations offered by the layer (`sleep`, channel waits,
   `rt.http` requests and stream reads, `rt.net` reads, process waits)
   observe the token and stop early. Each blocking resource registers a
   close action with the current scope; cancelling the scope runs them.
5. Timed `deref` ignores the caller's cancellation (the operation owner
   relies on this).
6. Blocking operations behave as pinned let-go does today: a cancelled
   `sleep` or wait throws `Cancelled`. The conformance suite pins this per
   operation; where let-go's behaviour for an operation is unclear, the
   builder probes the pinned runtime and records it. (Design call: match
   current behaviour; today's code tolerates both because it polls
   `cancelled?`.)

The token tree, task registry and close-action bookkeeping are portable
code. Each dialect supplies only the hooks it must: a cancellable wait
(sleep and channel waits that wake when the token is cancelled) and the
dynamic-var conveyance into spawned tasks if its `future` does not convey
bindings. The let-go implementation may instead pass through to let-go's
native scopes; the conformance suite decides whether that is equivalent.

### Errors

`rt.error` offers two catch forms (decided by the user):

- **catch-everything**: catches any thrown value, `Cancelled` included.
  This is exactly what `(catch Object e …)` does on let-go today, so the
  step-1 migration replaces all 804 sites with it mechanically, with no
  behaviour change.
- **catch-errors**: catches any thrown value except `Cancelled`, which
  propagates. Sites move from catch-everything to catch-errors one at a
  time, later, each with a test showing the cancel path still cleans up.

Both must expose the caught value with its `ex-data` on every dialect
(jank's `catch :default` loses it today, so the jank implementation may
need a different mechanism). A plain `Object` → `Throwable` sweep is not
used: on let-go `catch Throwable` excludes `Cancelled` (a silent behaviour
change at every site), and jank has no `Throwable`.

### Model-written code

Model-written code targets a portable subset: a fixed allowlist of
`clojure.core` (no host interop, no `#?`), `clojure.string`,
`clojure.set`, and the capability fronts that are safe for tools. The
evaluator rejects code that uses anything else before evaluating it, with
an error the model can act on. Cancellation checkpoints are inserted
against the subset's own forms, so they are written once, not per
dialect's macro expansion.

Design calls:
- The checker works on the raw forms. Every symbol must resolve to the
  allowlist, and the allowlist contains only macros whose expansion stays
  inside the subset, so a macro cannot smuggle in interop.
- Checkpoints go where `evaluator.lg` puts them today (every `recur`,
  every `fn` entry and call head), so a loop without a checkpoint cannot
  exist.
- Restricting model-written code to the subset is a deliberate behaviour
  change, chosen by the user; it is the one exception to the
  "no new features" non-goal.

### Portability debt is reported, not enforced (decided 2026-12-16)

Code written for let-go alone must keep working and keep its suite green.
Application code, freehand included, should not have to know the
compatibility layer exists.

- The hard checks are the ones only portability work can break: where
  reader conditionals may appear, clause order and keys, `:default` naming
  only `impl.portable`, `impl.portable` staying host-free, and the
  implementation-selection test. They fail the run on every dialect.
- Direct use of a let-go host namespace (`os io json http net async
  bencode hash math term syscall`), raw catch-alls (`(catch Object …)`,
  `(thrown? Object …)`), and let-go `clojure.core` extras outside
  `src/attractor/rt/` are portability debt. They are not a test failure.
  A report lists them by namespace and kind (`lgx portability-report`,
  also a CI artifact) and feeds each non-let-go dialect's todo list.
- The fronts are the project's ordinary runtime library: documented, named
  for what they do, the natural first choice for new code. Nothing forces
  their use; migrations move existing code onto them with the codemod.
- Most application code should reach the host through domain APIs
  (`attractor.execution` for files and processes, for example) rather than
  through fronts or host namespaces, so the portable surface stays small.

### Conformance suite and todo lists

- `test/conformance/` holds behaviour tests for each capability and for the
  subset evaluator. They are `.cljc`, contain no reader conditionals beyond
  what the lint allows, and run unchanged on every dialect.
- The existing application test suite also runs on every dialect once the
  code is shared.
- Each dialect has `test/conformance/known_failures/<dialect>.edn`, listing
  tests expected to fail. A listed test that passes fails the run as stale,
  so the list is truthful in both directions.
- Each run emits that dialect's todo list: failures grouped by capability,
  with test names and messages, as a CI artifact. That is the generated
  todo list.

### CI

A matrix of dialect × OS (ubuntu, macOS) runs the full suite and the
conformance suite. A dialect is either required (its cells block merges)
or in progress (its cells run, publish the todo list, and do not block).
let-go and, once it passes, JVM are required; jolt and jank start in
progress. The list of required dialects lives in one place.

Design calls:
- A dialect becomes required when its known-failures file is empty and
  the conformance and full suites pass on every OS cell on main for a week
  of merges.
- Before the first new matrix cell lands, two separate PRs: fix the flaky
  FIFO timeout test in `codex_agent_test.lg`, and run CI once per PR rather
  than on both push and pull_request. Otherwise every added cell multiplies
  flaky blocks.
- jank's libcurl is a system dependency installed on the runner (Homebrew
  on macOS, apt on Ubuntu), not vendored.

### Migration order

Each step lands as its own PRs and keeps the let-go suite green.

1. Create the fronts with portable defaults where possible and let-go
   implementations for the host parts; move call
   sites to them (including the 804 catch-alls, `bytes`, `base64`, `now`,
   bare `sleep`, `core/scope-*`, Go time interop). The conformance suite
   and lint start here, running on let-go.
2. Rename `.lg` to `.cljc` across `src` and `test` and adapt `lgx.edn`,
   the test runner and scripts. let-go keeps running from `.cljc`.
3. JVM: implementations, `deps.edn`, dialect-neutral test runner, CI cell.
4. jolt: first install it and probe its feature keys and loader order
   (the facts above come from its docs); then implementations, reusing
   `impl.clj` where its `java.*` emulation works, and a CI cell.
5. jank: implementations over C++ interop and libcurl, CI cell. Its host
   hooks include a cancellable wait and a clock (it has neither `sleep` nor
   `System/currentTimeMillis`), via C++ (`std::condition_variable`,
   `std::chrono`).

## Left to the builder

- Exact function signatures inside each front, provided call-site shapes
  are kept.
- The `rt.json` contract (key style, integer exactness, whether `1.0`
  stays a float, empty-seq handling), settled by auditing call sites and
  pinned in conformance tests.
- The exact allowlist for the portable subset, and the evaluator's
  rejection messages.
- How the jank implementation reaches libcurl, processes and files.
- Whether tiny-tui is ported or replaced on non-let-go dialects.
- Test runner structure, task runner (lgx, deps aliases, bb), and how CI
  installs each dialect.
- Splitting step 1 into reviewable PRs.
