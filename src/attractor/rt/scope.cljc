(ns attractor.rt.scope
  "Structured-concurrency front (design: Scope contract). No portable
   implementation exists yet, so only dialects with a host implementation are
   supported.

   open starts a scope that becomes the calling thread's ambient scope; work
   spawned from that thread through future (and functions made by bound-fn*)
   runs under it, transitively. (close! scope timeout-ms) cancels the scope
   and every descendant, then waits for their tasks (0 waits indefinitely)
   and restores the opener's previous scope. live is the number of tasks
   still registered under a scope. cancelled? reads the current scope's
   token and stays true once cancelled. sleep returns nil, or throws the
   cancellation condition when the current scope is cancelled; catch it with
   (attractor.rt.error/try* ... (catch :cancelled e ...))."
  (:refer-clojure :exclude [open close! future bound-fn* sleep])
  (:require #?(:lg [attractor.rt.impl.lg.scope :as impl])))

(def implementation impl/id)

(defn open
  "Opens a child of the current scope and makes it the ambient scope."
  []
  (impl/open))

(defn close!
  "Cancels scope and its descendants, then waits up to timeout-ms (0: no
   limit) for their tasks."
  [scope timeout-ms]
  (impl/close! scope timeout-ms))

(defn live
  "Number of tasks still registered under scope."
  [scope]
  (impl/live scope))

(defn cancelled?
  "True once the current scope has been cancelled."
  []
  (impl/cancelled?))

(defn sleep
  "Sleeps ms milliseconds; throws the cancellation condition when the
   current scope is cancelled."
  [ms]
  (impl/sleep ms))

(defmacro future
  "Runs body in a task under the current scope, conveying dynamic bindings;
   returns a derefable for its value."
  [& body]
  (impl/future-form body))

(defn bound-fn*
  "f wrapped to run with the dynamic bindings (and scope) current now."
  [f]
  (impl/bound-fn* f))
