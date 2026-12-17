(ns conformance.proc-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [attractor.rt.env :as env]
            [attractor.rt.error :as err]
            [attractor.rt.proc :as proc]))

(deftest sh-returns-exit-out-err
  (let [r (proc/sh "/bin/sh" "-c" "echo hi; echo err >&2; exit 3")]
    (is (= {:exit 3 :out "hi\n" :err "err\n"}
           {:exit (:exit r) :out (:out r) :err (:err r)}))))

(deftest sh-result-is-a-plain-map
  (is (= #{:exit :out :err} (set (keys (proc/sh "/usr/bin/true"))))))

(deftest sh-dir-env-in
  (let [r (proc/sh {:dir "/tmp" :env {"RT_PROC_X" "1"} :in "abc"}
                   "/bin/sh" "-c" "pwd; echo $RT_PROC_X; cat")]
    (is (= 0 (:exit r)))
    (is (= "/tmp\n1\nabc" (:out r)))))

(deftest sh-quotes-hostile-arguments
  (let [hostile "it's \"q\" $HOME `x` ; echo pwned"
        r (proc/sh {:in "z"} "/bin/sh" "-c" "printf '%s|' \"$1\"; cat" "sh" hostile)]
    (is (= (str hostile "|z") (:out r)))))

(deftest sh-start-failure-category
  (doseq [call [#(proc/sh "/nonexistent/rt-proc-prog")
                #(proc/sh {:dir "/tmp"} "/nonexistent/rt-proc-prog")]]
    (let [data (err/try* (call) nil (catch :all e (ex-data e)))]
      (is (= :process-start-failed (:category data))))))

(deftest setenv-overlay-reaches-child-process
  (env/setenv! "ATTRACTOR_RT_PROBE_PROC_71c2" "1")
  (is (str/includes? (:out (proc/sh "/usr/bin/env")) "ATTRACTOR_RT_PROBE_PROC_71c2=1"))
  (is (str/includes? (:out (proc/sh {:env {"RT_PROC_Y" "2"}} "/usr/bin/env"))
                     "ATTRACTOR_RT_PROBE_PROC_71c2=1")))

(deftest pid-is-positive
  (is (pos? (proc/pid)))
  (is (integer? (proc/pid))))
