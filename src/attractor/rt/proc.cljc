(ns attractor.rt.proc
  "Subprocess front. No portable implementation exists, so only the
   dialects with a host implementation are supported.

   (sh prog & args) and (sh opts prog & args) run a program and return
   {:exit :out :err} (a plain map). opts is a map of :dir (working
   directory), :env (extra variables) and :in (stdin text). A non-zero exit
   never throws. A program that cannot start throws ex-info with
   :category :process-start-failed. Variables set through
   attractor.rt.env/setenv! reach the child; :env wins over them."
  (:require [attractor.rt.env :as env]
            #?(:lg [attractor.rt.impl.lg.proc :as impl])))

(def implementation impl/id)

(defn sh
  "Runs prog with args; see the namespace docstring for the optional opts map."
  [& args]
  (if (map? (first args))
    (let [opts (first args)]
      (impl/sh-wrapped (select-keys opts [:dir :in])
                       (merge (env/env-overlay) (:env opts))
                       (rest args)))
    (impl/sh-direct args)))

(defn exit
  "Terminates the process with status code."
  [code]
  (impl/exit code))

(defn pid
  "The current process id, as a long."
  []
  (impl/pid))
