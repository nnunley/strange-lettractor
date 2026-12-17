(ns conformance.wait-test
  "Waits through attractor.rt.wait, including scope contract item 5 (timed
   deref ignores the caller's cancellation) and item 6 for alts!."
  (:require [clojure.test :refer [deftest is]]
            [attractor.rt.error :as err]
            [attractor.rt.scope :as scope]
            [attractor.rt.text :as text]
            [attractor.rt.wait :as wait]
            [conformance.scope-test :refer [in-cancelled-scope]]))

(defn- elapsed-ms [f]
  (let [t0 (text/now-ms) v (f)] [v (- (text/now-ms) t0)]))

(deftest timed-deref-returns-delivered-value
  (let [p (promise)]
    (deliver p :v)
    (is (= :v (wait/deref p 1000 :timeout)))))

(deftest timed-deref-ignores-caller-cancellation
  (let [r (in-cancelled-scope
            (fn []
              (let [slept (err/try* (scope/sleep 5000) :slept (catch :cancelled _ :cancelled))
                    cancelled (scope/cancelled?)
                    [v ms] (elapsed-ms #(wait/deref (promise) 100 :timeout))]
                {:slept slept :cancelled cancelled :v v :ms ms})))]
    (is (= :cancelled (:slept r)) "the caller was cancelled before the deref")
    (is (true? (:cancelled r)))
    (is (= :timeout (:v r)))
    (is (<= 80 (:ms r)) "blocked for the timeout, did not return at once")
    (is (< (:ms r) 2000))))

(deftest alts-wakes-on-value-and-timeout
  (let [ch (wait/chan 1)]
    (scope/future (scope/sleep 20) (wait/offer! ch :v))
    (let [[[v port] ms] (elapsed-ms #(wait/alts! [ch (wait/timeout 2000)]))]
      (is (= :v v))
      (is (identical? ch port))
      (is (< ms 1500))))
  (let [ch (wait/chan 1) t (atom nil)
        [[v port] ms] (elapsed-ms #(wait/alts! [ch (reset! t (wait/timeout 100))]))]
    (is (nil? v))
    (is (identical? @t port))
    (is (<= 80 ms))
    (is (< ms 2000))))

(deftest cancelled-alts-returns-nil-at-once
  ;; Pinned let-go behaviour (probed): a cancelled caller's alts! returns nil
  ;; immediately instead of throwing Cancelled.
  (let [r (in-cancelled-scope
            (fn []
              (err/try* (scope/sleep 5000) (catch :cancelled _ nil))
              (elapsed-ms #(wait/alts! [(wait/chan 1) (wait/timeout 2000)]))))]
    (is (nil? (first r)))
    (is (< (second r) 1000))))

(deftest offer-poll-and-close
  (let [ch (wait/chan 1)]
    (is (nil? (wait/poll! ch)))
    (is (true? (wait/offer! ch 1)))
    (is (not (wait/offer! ch 2)) "a full buffer refuses the offer")
    (is (= 1 (wait/poll! ch)))
    (wait/close! ch)
    (is (nil? (wait/poll! ch))))
  (is (some? (wait/chan))))
