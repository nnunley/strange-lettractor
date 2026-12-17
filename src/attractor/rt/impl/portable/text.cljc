(ns attractor.rt.impl.portable.text
  "Plain-Clojure text helpers shared by every dialect: base64 and HTTP
   dates, using only arithmetic and bit operations.")

(def ^:private alphabet
  "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/")

(def ^:private sextet-of (zipmap alphabet (range 64)))

(defn base64-encode
  "Standard padded base64 of a sequence of bytes (signed or unsigned)."
  [bs]
  (let [v (mapv #(bit-and % 255) bs)
        n (count v)
        ch (fn [x shift] (nth alphabet (bit-and (bit-shift-right x shift) 63)))]
    (loop [i 0 out (transient [])]
      (if (>= i n)
        (apply str (persistent! out))
        (let [left (- n i)
              x (bit-or (bit-or (bit-shift-left (nth v i) 16)
                                (bit-shift-left (if (> left 1) (nth v (+ i 1)) 0) 8))
                        (if (> left 2) (nth v (+ i 2)) 0))]
          (recur (+ i 3)
                 (conj! out (str (ch x 18) (ch x 12)
                                 (if (> left 1) (ch x 6) "=")
                                 (if (> left 2) (ch x 0) "=")))))))))

(defn- illegal [s i]
  (ex-info (str "base64-decode: illegal base64 data at input byte " i)
           {:input-byte i :input s}))

(defn base64-decode
  "Byte array of standard padded base64 text. Carriage returns and line
   feeds are skipped; anything else malformed throws ex-info."
  [s]
  (let [cs (vec (remove #{\return \newline} s))
        n (count cs)]
    (when-not (zero? (mod n 4))
      (throw (illegal s n)))
    (let [last-group (- n 4)
          value (fn [i] (get sextet-of (nth cs i)))]
      (loop [i 0 out (transient [])]
        (if (>= i n)
          (byte-array (persistent! out))
          (let [pad (cond (not= (nth cs (+ i 3)) \=) 0
                          (not= (nth cs (+ i 2)) \=) 1
                          :else 2)
                a (value i)
                b (value (+ i 1))
                c (if (< pad 2) (value (+ i 2)) 0)
                d (if (< pad 1) (value (+ i 3)) 0)]
            (when (or (nil? a) (nil? b) (nil? c) (nil? d)
                      (and (pos? pad) (not= i last-group)))
              (throw (illegal s i)))
            (let [x (bit-or (bit-or (bit-shift-left a 18) (bit-shift-left b 12))
                            (bit-or (bit-shift-left c 6) d))
                  out (conj! out (unchecked-byte (bit-and (bit-shift-right x 16) 255)))
                  out (if (< pad 2) (conj! out (unchecked-byte (bit-and (bit-shift-right x 8) 255))) out)
                  out (if (< pad 1) (conj! out (unchecked-byte (bit-and x 255))) out)]
              (recur (+ i 4) out))))))))

(def ^:private month-names
  ["Jan" "Feb" "Mar" "Apr" "May" "Jun" "Jul" "Aug" "Sep" "Oct" "Nov" "Dec"])

(def ^:private days-before-month [0 31 59 90 120 151 181 212 243 273 304 334])

(defn- leap-year? [y]
  (and (zero? (mod y 4)) (or (not (zero? (mod y 100))) (zero? (mod y 400)))))

(defn- days-in-month [y m]
  (if (and (= m 2) (leap-year? y))
    29
    (- (if (= m 12) 365 (get days-before-month m))
       (get days-before-month (dec m)))))

(defn utc-ms
  "Epoch milliseconds of a UTC calendar time, or nil when it does not exist.
   A second of 60 is accepted only as 23:59:60 and counts as the second
   after 23:59:59."
  [year month day hour minute second]
  (when (and (<= 1 month 12)
             (<= 1 day (days-in-month year month))
             (<= 0 hour 23)
             (<= 0 minute 59)
             (or (<= 0 second 59)
                 (and (= second 60) (= hour 23) (= minute 59))))
    (let [previous (dec year)
          days (+ (* 365 previous) (quot previous 4) (- (quot previous 100))
                  (quot previous 400) -719162
                  (get days-before-month (dec month))
                  (if (and (leap-year? year) (> month 2)) 1 0)
                  (dec day))]
      (* 1000 (+ (* days 86400) (* hour 3600) (* minute 60) second)))))

(defn- floor-div [a b] (quot (- a (mod a b)) b))

(defn epoch-ms->utc-fields
  "[year month day hour minute second] in UTC for epoch milliseconds."
  [ms]
  (let [secs (floor-div ms 1000)
        day-secs (mod secs 86400)
        z (+ (floor-div secs 86400) 719468)
        era (floor-div z 146097)
        doe (- z (* era 146097))
        yoe (quot (- doe (quot doe 1460) (- (quot doe 36524)) (quot doe 146096)) 365)
        doy (- doe (+ (* 365 yoe) (quot yoe 4) (- (quot yoe 100))))
        mp (quot (+ (* 5 doy) 2) 153)
        day (inc (- doy (quot (+ (* 153 mp) 2) 5)))
        month (if (< mp 10) (+ mp 3) (- mp 9))
        year (+ yoe (* era 400) (if (<= month 2) 1 0))]
    [year month day (quot day-secs 3600) (quot (mod day-secs 3600) 60) (mod day-secs 60)]))

(defn parse-http-date
  "Epoch milliseconds of an RFC 7231 IMF-fixdate such as
   \"Sun, 06 Nov 1994 08:49:37 GMT\", or nil when s is not a valid one."
  [s]
  (when-let [[_ day month year hour minute second]
             (re-matches #"(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), ([0-9]{2}) ([A-Z][a-z]{2}) ([0-9]{4}) ([0-9]{2}):([0-9]{2}):([0-9]{2}) GMT" (str s))]
    (when-let [m (some (fn [i] (when (= month (get month-names i)) (inc i))) (range 12))]
      (utc-ms (parse-long year) m (parse-long day)
              (parse-long hour) (parse-long minute) (parse-long second)))))
