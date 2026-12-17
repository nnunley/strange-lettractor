(ns conformance.http-test
  "HTTP client contract through attractor.rt.http, against the loopback
   context-discovery fixture (a separate process). Routes used: /state
   (JSON), /sse/v1 (paced SSE), /held/v1 (reply after 3 s, counted in
   held_requests before the wait) and /held-body/v1 (SSE that stalls after
   its first frames)."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [attractor.http-fixture :as fixture]
            [attractor.rt.error :as err]
            [attractor.rt.io :as rio]
            [attractor.rt.json :as rjson]
            [attractor.rt.scope :as scope]
            [attractor.rt.wait :as wait]
            [attractor.rt.http :as rhttp]))

(defn- failure
  "The error (f) throws, or nil."
  [f]
  (err/try* (f) nil (catch :all e e)))

(defn- held-requests [fx]
  (get (rjson/read (str (:body (rhttp/request {:url (str fx "/state")})))) "held_requests"))

(deftest request-returns-status-headers-body
  (fixture/run-fixture
    (fn [fx]
      (let [r (rhttp/request {:method :get :url (str fx "/state") :headers {"Accept" "application/json"}})]
        (is (= 200 (:status r)))
        (is (= "application/json" (get (:headers r) "content-type")))
        (is (= {"held_requests" 0 "tool_requests" 0} (rjson/read (str (:body r)))))
        (is (true? (:scope-cancellation (meta #'rhttp/request))))))))

(deftest stream-body-reads-lines
  (fixture/run-fixture
    (fn [fx]
      (let [r (rhttp/request {:method :post :url (str fx "/sse/v1") :body "{}" :as :stream
                              :timeout {:connect 5 :request 5 :stream_read 5}})
            lines (try (doall (rio/line-seq (:body r))) (finally (rio/close (:body r))))]
        (is (= 200 (:status r)))
        (is (= "event: response.created" (first lines)))
        (is (= "event: response.completed" (last (filter #(str/starts-with? % "event:") lines))))
        (is (= 3 (count (filter #{"event: response.output_text.delta"} lines))))))))

(deftest request-timeout-category
  (fixture/run-fixture
    (fn [fx]
      (testing "a reply held past :request"
        (let [e (failure #(rhttp/request {:method :post :url (str fx "/held/v1") :timeout {:request 0.3}}))]
          (is (= :http-request-timeout (:category (ex-data e))))
          (is (= "http request timeout after 300ms" (ex-message e)))))
      (testing "a stream stalled past :stream_read fails its read; typed-error names it"
        (let [r (rhttp/request {:method :post :url (str fx "/held-body/v1") :as :stream
                                :timeout {:request 5 :stream_read 0.3}})
              e (failure #(doall (rio/line-seq (:body r))))]
          (rio/close (:body r))
          (is (= :http-stream-read-timeout (:category (ex-data (rhttp/typed-error e)))))
          (is (= (ex-message e) (ex-message (rhttp/typed-error e))))))
      (testing "an unreachable host bounded by :connect"
        (let [e (failure #(rhttp/request {:url "http://10.255.255.1:9/" :timeout {:connect 0.3 :request 5}}))]
          (is (= :http-connect-timeout (:category (ex-data e))))))
      (testing "an error with no category is rethrown unchanged"
        (let [e (failure #(rhttp/request {:url "http://127.0.0.1:1/"}))]
          (is (some? e))
          (is (nil? (:category (ex-data e))))
          (is (str/includes? (ex-message e) "connection refused")))))))

(deftest cancelled-scope-aborts-request
  (fixture/run-fixture
    (fn [fx]
      (let [s (scope/open) out (promise)]
        (try
          (scope/future
            (deliver out (err/try* (rhttp/request {:method :post :url (str fx "/held/v1")})
                                   {:returned true}
                                   (catch :all e {:category (:category (ex-data e))
                                                  :at (System/currentTimeMillis)}))))
          (loop [n 0]
            (when (and (< n 300) (not (pos? (held-requests fx))))
              (scope/sleep 10) (recur (inc n))))
          (is (pos? (held-requests fx)) "the server received the request before close!")
          (finally
            (let [closed-at (System/currentTimeMillis)]
              (scope/close! s 0)
              (let [result (wait/deref out 3000 :none)]
                (is (= :http-cancelled (:category result)) (pr-str result))
                (is (and (number? (:at result)) (< (- (:at result) closed-at) 500))
                    (pr-str result))))))))))
