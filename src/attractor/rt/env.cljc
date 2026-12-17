(ns attractor.rt.env
  "Environment front: variables and the working directory.

   The implementation is split like attractor.rt.text. The overlay of
   variables set through this front is plain Clojure in
   attractor.rt.impl.portable.env on every dialect. The host half (the
   process environment and cwd) is the dialect's own, required under its
   feature key. On let-go setenv! also writes the process environment so
   child processes keep inheriting values (dotenv relies on this).
   `implementation` names the host half."
  (:require [attractor.rt.impl.portable.env :as overlay]
            #?(:lg [attractor.rt.impl.lg.env :as impl])))

(def implementation impl/id)

(defn getenv
  "The value of environment variable name: the overlay's if set through
   setenv!, else the process environment's; nil or \"\" when unset."
  [name]
  (let [overlaid (overlay/lookup name)]
    (if (some? overlaid) overlaid (impl/getenv name))))

(defn setenv!
  "Sets name to value for later getenv calls and for child processes."
  [name value]
  (overlay/record! name value)
  (impl/setenv-process! name value)
  nil)

(defn env-overlay
  "Map of every variable set through setenv!."
  []
  (overlay/snapshot))

(defn cwd
  "The current working directory."
  []
  (impl/cwd))
