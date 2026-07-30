(ns snakeyaml-engine.reader-test
  (:require [clojure.test :refer [deftest is testing]]
            [snakeyaml-engine.reader :as reader]
            [snakeyaml-engine.types :as types]))

(deftest reads-ascii-and-marks
  (let [r (reader/make-reader "ab")]
    (is (= (int \a) (reader/peek-codepoint r)))
    (is (= (int \b) (reader/peek-at r 1)))
    (is (= (int \a) (reader/forward! r)))
    (let [mark (reader/mark r)]
      (is (= 1 (types/mark-index-of mark)))
      (is (= 1 (types/mark-line-of mark)))
      (is (= 2 (types/mark-column-of mark))))
    (is (= (int \b) (reader/forward! r)))
    (is (reader/eof? r))))

(deftest skips-bom
  (let [r (reader/make-reader "\uFEFFkey")]
    (is (= (int \k) (reader/peek-codepoint r)))
    (is (= 3 (reader/byte-offset r)))))

(deftest reads-unicode-codepoints
  (let [r (reader/make-reader "©😀")]
    (is (= 0xA9 (reader/peek-codepoint r)))
    (is (= 0x1F600 (reader/peek-at r 1)))
    (reader/forward! r)
    (is (= 2 (reader/byte-offset r)))
    (is (= 0x1F600 (reader/forward! r)))
    (is (= 6 (reader/byte-offset r)))
    (is (reader/eof? r))))

(deftest normalizes-line-breaks
  (testing "CRLF is one line transition and two mark indices"
    (let [r (reader/make-reader "\r\nx")]
      (is (= "\n" (reader/forward-line! r)))
      (let [mark (reader/mark r)]
        (is (= 2 (types/mark-index-of mark)))
        (is (= 2 (types/mark-line-of mark)))
        (is (= 1 (types/mark-column-of mark))))
      (is (= (int \x) (reader/peek-codepoint r)))))
  (testing "NEL is normalized to LF"
    (is (= "\n" (reader/forward-line! (reader/make-reader "\u0085"))))))

(deftest rejects-control-characters
  (let [error (try
                (reader/peek-codepoint (reader/make-reader "\u0001"))
                nil
                (catch #?(:clj Exception :glj go/any) e e))]
    (is error)
    (is (= :reader (:stage (ex-data error))))
    (is (= 0 (:index (ex-data error))))))
