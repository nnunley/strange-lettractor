(ns conformance.term-test
  "Terminal front. Tests run with stdout redirected, so size is usually nil;
   the contract is the shape either way."
  (:require [clojure.test :refer [deftest is]]
            [attractor.rt.error :as err]
            [attractor.rt.term :as term]))

(deftest term-size-is-pair-or-nil
  (let [size (term/size)]
    (is (or (nil? size)
            (and (vector? size) (= 2 (count size)) (every? pos-int? size)))
        (pr-str size))))

(deftest tty-is-boolean-or-throws-for-a-non-file-handle
  ;; let-go throws for a handle with no file descriptor (a captured *out*).
  (doseq [handle [*in* *out*]]
    (let [result (err/try* (term/tty? handle) (catch :all _ ::threw))]
      (is (or (boolean? result) (= ::threw result))))))

(deftest write-and-flush-go-to-out
  (is (= "a\r\nb" (with-out-str (term/write "a\r\n") (term/write "b") (term/flush)))))
