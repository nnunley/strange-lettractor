(ns conformance.proc-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [attractor.rt.env :as env]
            [attractor.rt.error :as err]
            [attractor.rt.fs :as fs]
            [attractor.rt.proc :as proc]
            [attractor.rt.scope :as scope]
            [attractor.rt.text :as text]))

(deftest sh-returns-exit-out-err
  (let [r (proc/sh "/bin/sh" "-c" "echo hi; echo err >&2; exit 3")]
    (is (= {:exit 3 :out "hi\n" :err "err\n"}
           {:exit (:exit r) :out (:out r) :err (:err r)}))))

(deftest sh-result-is-a-plain-map
  (is (= #{:exit :out :err} (set (keys (proc/sh "/usr/bin/true"))))))

(deftest wrapped-programs-found-on-path
  ;; Names that are also shell builtins still run the program on PATH.
  (doseq [opts [{:dir "/tmp"} {:env {"RT_PROC_P" "1"}}]]
    (is (= {:exit 0 :out "hi\n" :err ""} (proc/sh opts "echo" "hi")) (pr-str opts))
    (is (= "/tmp\n" (:out (proc/sh {:dir "/tmp"} "pwd"))))
    (is (= 0 (:exit (proc/sh opts "true"))))))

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

(defn- secret [label] (str "rt-proc-secret-" label "-" (random-uuid)))

(defn- process-table
  "Every process's full argv, one per line. No secret is in this argv."
  []
  (:out (proc/sh "/bin/ps" "-A" "-ww" "-o" "args=")))

(defn- argv-while-running
  "Runs (proc/sh opts ...) with a marker argv word in a future and returns
   the process table taken while the child is running (polled until the
   marker shows, at most 3 s), with whether the child finished in time."
  [opts]
  (let [marker (str "rt-proc-marker-" (random-uuid))
        child (scope/future (proc/sh opts "/bin/sh" "-c" "cat >/dev/null; sleep 2" marker))
        table (loop [n 0]
                (let [t (process-table)]
                  (if (or (str/includes? t marker) (>= n 30))
                    t
                    (do (scope/sleep 100) (recur (inc n))))))
        result (deref child 6000 ::timeout)]
    {:marker marker :table table :result result}))

(deftest secrets-stay-out-of-every-argv
  (let [overlay-secret (secret "overlay")]
    (env/setenv! "ATTRACTOR_RT_PROC_OVERLAY_SECRET" overlay-secret)
    (doseq [extra [{:env :secret} {:env :secret :dir "/tmp"} {}]]
      (let [in-secret (secret "in") env-secret (secret "env")
            opts (cond-> (assoc extra :in in-secret)
                   (:env extra) (assoc :env {"RT_PROC_SECRET" env-secret}))
            {:keys [marker table result]} (argv-while-running opts)]
        (is (str/includes? table marker) (str "child seen running " extra))
        (is (= 0 (:exit result)) (str "child finished " extra))
        (doseq [s [in-secret env-secret overlay-secret]]
          (is (not (str/includes? table s)) (str "secret in argv " extra)))))))

(deftest sh-stdin-only-runs-the-program-directly
  (let [{:keys [marker table]} (argv-while-running {:in "x"})
        line (first (filter #(str/includes? % marker) (str/split-lines table)))]
    (is (some? line))
    (is (str/starts-with? (str line) "/bin/sh -c cat >/dev/null; sleep 2 "))
    (is (not (str/includes? (str line) "attractor-proc-")) "no wrapper nonce")))

(deftest a-program-exiting-127-is-not-a-start-failure
  (doseq [opts [{:dir "/tmp"} {:env {"RT_PROC_Z" "1"}} {:in "x"}]]
    (let [r (proc/sh opts "/bin/sh" "-c" "cat >/dev/null; echo 'prog: not found' >&2; exit 127")]
      (is (= {:exit 127 :out "" :err "prog: not found\n"} r) (pr-str opts)))))

(deftest sh-opts-keep-exit-out-err
  (doseq [opts [{:in "in"} {:dir "/tmp" :in "in"} {:env {"RT_PROC_W" "w"}}]]
    (is (= {:exit 3 :out "out\n" :err "err\n"}
           (proc/sh opts "/bin/sh" "-c" "cat >/dev/null; echo out; echo err >&2; exit 3"))
        (pr-str opts))))

(deftest sh-large-stdin
  (let [big (apply str (repeat 300000 "a"))]
    (doseq [opts [{:in big} {:dir "/tmp" :in big}]]
      (is (= "300000" (str/trim (:out (proc/sh opts "/usr/bin/wc" "-c")))) (pr-str (keys opts))))))

(deftest start-failure-carries-the-native-cause
  (doseq [call [#(proc/sh "/nonexistent/rt-proc-prog")
                #(proc/sh {:in "x"} "/nonexistent/rt-proc-prog")]]
    (let [e (err/try* (call) nil (catch :all e e))]
      (is (= :process-start-failed (:category (ex-data e))))
      (is (some? (ex-cause e)))
      (is (str/includes? (ex-message e) "/nonexistent/rt-proc-prog")))))

(deftest wrapped-start-failures
  (doseq [[call text] [[#(proc/sh {:env {"A" "1"}} "rt-proc-no-such-program") "rt-proc-no-such-program"]
                       [#(proc/sh {:dir "/tmp"} "/nonexistent/rt-proc-prog") "/nonexistent/rt-proc-prog"]
                       [#(proc/sh {:dir "/nonexistent/rt-proc-dir"} "/bin/echo") "/nonexistent/rt-proc-dir"]]]
    (let [e (err/try* (call) nil (catch :all e e))]
      (is (= :process-start-failed (:category (ex-data e))) text)
      (is (some? (ex-cause e)) text)
      (is (str/includes? (str (ex-message e)) text)))))

(deftest env-option-wins-over-the-overlay
  (env/setenv! "ATTRACTOR_RT_PROC_BOTH" "overlay")
  (is (= "opt\n" (:out (proc/sh {:env {"ATTRACTOR_RT_PROC_BOTH" "opt"}}
                                "/bin/sh" "-c" "echo $ATTRACTOR_RT_PROC_BOTH")))))

(deftest env-option-values-are-taken-literally
  (let [hostile "it's \"q\" $HOME `x` ; echo pwned\nline2"]
    (is (= (str hostile "|")
           (:out (proc/sh {:env {"RT_PROC_H" hostile}} "/bin/sh" "-c" "printf '%s|' \"$RT_PROC_H\""))))))

(deftest sh-runs-to-completion-when-its-scope-closes
  ;; Pinned let-go behaviour: sh does not observe scope cancellation, and
  ;; close! waits for the running program.
  (let [s (scope/open)
        tasks (mapv (fn [call] (scope/future (err/try* [:ok (call)] (catch :all e [:threw e]))))
                    [#(proc/sh "/bin/sleep" "1")
                     #(proc/sh {:in "x"} "/bin/sh" "-c" "cat >/dev/null; sleep 1")
                     #(proc/sh {:dir "/tmp"} "/bin/sleep" "1")])]
    (scope/sleep 100)
    (let [started (text/now-ms)]
      (scope/close! s 5000)
      (let [elapsed (- (text/now-ms) started)]
        (is (<= 600 elapsed 4000) (str "close! took " elapsed " ms"))))
    (doseq [t tasks]
      (let [[kind r] (deref t 3000 [:timeout])]
        (is (= :ok kind))
        (is (= 0 (:exit r)))))))

(defn- within
  "(f) in a future, waited on for at most 10 s: its value, [:threw data
   message] if it threw, or ::timeout."
  [f]
  (deref (scope/future (err/try* (f) (catch :all e [:threw (ex-data e) (ex-message e)])))
         10000 ::timeout))

(defn- start-failure? [r]
  (and (vector? r) (= :threw (first r)) (= :process-start-failed (:category (second r)))))

(deftest env-key-d-does-not-move-the-child
  (let [cwd (:out (proc/sh "/bin/pwd"))]
    (is (= {:exit 0 :out (str cwd "/etc\n") :err ""}
           (within #(proc/sh {:env {"d" "/etc"}} "/bin/sh" "-c" "pwd; echo $d"))))))

(deftest env-key-f-does-not-delete-its-file
  (let [victim (str (fs/temp-dir) "/rt-proc-victim-" (proc/pid) "-" (text/now-ms))]
    (fs/spit victim "keep")
    (try
      (is (= {:exit 0 :out (str victim "\n") :err ""}
             (within #(proc/sh {:env {"f" victim}} "/bin/sh" "-c" "echo $f"))))
      (is (fs/exists? victim) "file still there")
      (finally (when (fs/exists? victim) (fs/delete victim))))))

(deftest env-key-n-keeps-start-failure-detection
  (is (= {:exit 0 :out "v\n" :err ""} (within #(proc/sh {:env {"n" "v"}} "/bin/sh" "-c" "echo $n"))))
  (let [r (within #(proc/sh {:env {"n" "x"}} "rt-proc-no-such-program"))]
    (is (start-failure? r) (pr-str r))
    (is (str/includes? (str (last r)) "rt-proc-no-such-program"))))

(deftest env-keys-x-p-o-reach-the-child-unchanged
  ;; A bare program name runs the PATH search, which used these names.
  (is (= {:exit 0 :out "x=kx p=kp o=ko\n" :err ""}
         (within #(proc/sh {:env {"x" "kx" "p" "kp" "o" "ko"}} "sh" "-c" "echo x=$x p=$p o=$o")))))

(deftest env-path-without-rm
  (let [path "/nonexistent/rt-proc-bin"]
    (is (= {:exit 0 :out (str path "\n") :err ""}
           (within #(proc/sh {:env {"PATH" path}} "/bin/sh" "-c" "echo $PATH"))))
    (testing "a missing program is still a start failure"
      (doseq [prog ["/nonexistent/rt-proc-prog" "rt-proc-no-such-program"]]
        (let [r (within #(proc/sh {:env {"PATH" path}} prog))]
          (is (start-failure? r) (pr-str r))
          (is (str/includes? (str (last r)) prog)))))
    (testing "a bare name is looked up on the :env PATH"
      (is (start-failure? (within #(proc/sh {:env {"PATH" path}} "echo" "hi")))))))

(deftest env-keys-with-the-reserved-prefix-are-rejected
  (let [r (within #(proc/sh {:env {"__attractor_n" "x"}} "/usr/bin/true"))]
    (is (and (vector? r) (= :threw (first r))) (pr-str r))
    (is (str/includes? (str (last r)) "__attractor_n"))))
