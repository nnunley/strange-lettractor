(ns attractor.rt.proc
  "Subprocess front. No portable implementation exists, so only the
   dialects with a host implementation are supported.

   (sh prog & args) and (sh opts prog & args) run a program and return
   {:exit :out :err} (a plain map). opts is a map of :dir (working
   directory), :env (extra variables) and :in (stdin text). A non-zero exit
   never throws. A program that cannot start throws ex-info with
   :category :process-start-failed and the native error as its cause where
   the dialect has one. Variables set through attractor.rt.env/setenv!
   reach the child on every dialect; :env wins over them. :env keys must be
   shell variable names and must not start with __attractor_ (reserved for
   a dialect's wrapper); either mistake throws ex-info naming the key.

   Secrets: :in and :env values never appear in any process's argv (a
   dialect that must wrap the program passes them on stdin or through a
   file only the user can read). Callers put secrets in :in, never in args.

   Cancellation: sh does not observe the current scope. A program runs to
   completion even when its scope is closed or already cancelled, and
   close! on that scope waits for it like any other task."
  (:require #?(:lg [attractor.rt.impl.lg.proc :as impl])))

(def implementation impl/id)

(defn sh
  "Runs prog with args; see the namespace docstring for the optional opts map."
  [& args]
  (if (map? (first args))
    (impl/sh-opts (select-keys (first args) [:dir :env :in]) (rest args))
    (impl/sh-direct args)))

(defn exit
  "Terminates the process with status code."
  [code]
  (impl/exit code))

(defn pid
  "The current process id, as a long."
  []
  (impl/pid))
