;; SPDX-License-Identifier: MIT
(ns snakeyaml-engine.conformance-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [snakeyaml-engine.core :as yaml]))

(def event-names
  {:stream-start "+STR"
   :stream-end "-STR"
   :document-start "+DOC"
   :document-end "-DOC"
   :mapping-start "+MAP"
   :mapping-end "-MAP"
   :sequence-start "+SEQ"
   :sequence-end "-SEQ"
   :scalar "=VAL"
   :alias "=ALI"
   :comment "=COM"})

(def comment-type-names
  {:block "BLOCK"
   :in-line "IN_LINE"
   :blank-line "BLANK_LINE"})

(def style-names
  {:plain ":"
   :single-quoted "'"
   :double-quoted "\""
   :literal "|"
   :folded ">"})

(def pinned-case-count 402)

(defn- escape-value [value]
  (-> value
      (str/replace "\\" "\\\\")
      (str/replace "\u0000" "\\0")
      (str/replace "\u0007" "\\a")
      (str/replace "\u0008" "\\b")
      (str/replace "\t" "\\t")
      (str/replace "\n" "\\n")
      (str/replace "\u000b" "\\v")
      (str/replace "\u000c" "\\f")
      (str/replace "\r" "\\r")
      (str/replace "\u001b" "\\e")
      (str/replace "\u0085" "\\N")
      (str/replace "\u00a0" "\\_")
      (str/replace "\u2028" "\\L")
      (str/replace "\u2029" "\\P")))

(defn- format-event [event]
  (let [name (get event-names (:event event))
        parts
        (if (= name "=COM")
          [name (get comment-type-names (:comment-type event)) (:value event)]
          (cond-> [name]
          (and (= name "+DOC") (:explicit? event)) (conj "---")
          (and (= name "-DOC") (:explicit? event)) (conj "...")
          (and (= name "+MAP") (:flow? event)) (conj "{}")
          (and (= name "+SEQ") (:flow? event)) (conj "[]")
          (:anchor event) (conj (str "&" (:anchor event)))
          (:tag event) (conj (str "<" (:tag event) ">"))
          (:alias event) (conj (str "*" (:alias event)))
          (contains? event :value)
          (conj (str (get style-names (or (:style event) :plain))
                     (escape-value (:value event))))))]
    (str (str/join " " parts) "\n")))

(defn- format-events [events]
  (str/join "" (map format-event events)))

(defn- suite-root []
  (io/file
       (or (System/getenv "SNAKEYAML_TEST_SUITE_DIR")
           "../snakeyaml-engine/src/test/resources/comprehensive-test-suite-data")))

(defn- case-directories [root]
  (->> (.listFiles root)
       (filter #(.isDirectory ^java.io.File %))
       (filter #(re-matches #"[A-Z0-9]{4}"
                            (.getName ^java.io.File %)))
       (mapcat
        (fn [id-directory]
          (if (.exists (io/file id-directory "in.yaml"))
            [id-directory]
            (->> (.listFiles id-directory)
                 (filter #(.isDirectory ^java.io.File %))
                 (filter #(.exists (io/file % "in.yaml")))))))
       (sort-by #(.getPath ^java.io.File %))))

(defn- case-id [root case-directory]
  (subs (.getPath case-directory)
        (inc (count (.getPath root)))))

(defn- selected-case? [id]
  (if-let [selection (System/getenv "YAML_TEST_SUITE_CASES")]
    (let [wanted (set (remove str/blank?
                              (str/split selection #"[,\s]+")))
          top-level (first (str/split id #"/"))]
      (or (contains? wanted id)
          (contains? wanted top-level)))
    true))

(defn- decode64 [value]
  (String. (.decode (java.util.Base64/getDecoder) value)
           java.nio.charset.StandardCharsets/UTF_8))

(defn- oracle-results []
  (let [path (System/getenv "SNAKEYAML_ORACLE_TSV")]
    (when-not path
      (throw (ex-info "SNAKEYAML_ORACLE_TSV is required" {})))
    (into {}
          (map
           (fn [line]
             (let [[id status encoded] (str/split line #"\t" 3)]
               [id {:status status :payload (decode64 encoded)}])))
          (remove str/blank? (str/split-lines (slurp path))))))

(defn- run-case [root oracle case-directory]
  (let [input (slurp (io/file case-directory "in.yaml"))
        id (case-id root case-directory)
        expected (get oracle id)]
    (try
      (let [actual (format-events (yaml/parse-string input))]
        {:pass (and (= "OK" (:status expected))
                    (= (:payload expected) actual))
         :reason (if (= "OK" (:status expected))
                   :event-mismatch
                   :oracle-rejected)
         :expected (:payload expected)
         :actual actual})
      (catch Throwable error
        {:pass (= "ERR" (:status expected))
         :reason :port-rejected
         :expected-status (:status expected)
         :message (.getMessage error)}))))

(deftest yaml-test-suite-event-conformance
  (let [root (suite-root)
        oracle (oracle-results)]
    (is (.isDirectory root)
        (str "missing YAML test suite: " (.getPath root)))
    (let [results
          (for [case-directory (case-directories root)
            :let [id (case-id root case-directory)]
            :when (selected-case? id)]
            [id (run-case root oracle case-directory)])
          failures (remove (comp :pass second) results)]
      (is (= pinned-case-count (count results))
          "the pinned YAML Test Suite case set changed")
      (is (= pinned-case-count (count oracle))
          "the pinned Java oracle case set changed")
      (is (empty? failures)
          (pr-str
           {:total (count results)
            :passed (count (filter (comp :pass second) results))
            :failed (count failures)
            :failures
            (mapv (fn [[id result]]
                    [id (dissoc result :pass :expected :actual)])
                  (take 50 failures))})))))

(deftest comment-event-conformance
  (let [root (io/file "test/resources/comment-cases")
        oracle-path (System/getenv "SNAKEYAML_COMMENT_ORACLE_TSV")]
    (is oracle-path "SNAKEYAML_COMMENT_ORACLE_TSV is required")
    (when oracle-path
      (let [oracle
            (into {}
                  (map
                   (fn [line]
                     (let [[id status encoded] (str/split line #"\t" 3)]
                       [id {:status status :payload (decode64 encoded)}])))
                  (remove str/blank? (str/split-lines (slurp oracle-path))))
            results
            (for [case-directory (case-directories root)
                  :let [id (case-id root case-directory)
                        input (slurp (io/file case-directory "in.yaml"))
                        expected (get oracle id)
                        actual (format-events
                                (yaml/parse-string
                                 input {:parse-comments? true}))]]
              [id {:pass (and (= "OK" (:status expected))
                              (= (:payload expected) actual))
                   :expected (:payload expected)
                   :actual actual}])
            failures (remove (comp :pass second) results)]
        (is (= (count oracle) (count results)))
        (is (empty? failures)
            (pr-str failures))))))
