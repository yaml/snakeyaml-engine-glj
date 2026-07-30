;; Copyright 2026 The snakeyaml-engine-clj Contributors
;; SPDX-License-Identifier: Apache-2.0
(ns snakeyaml-engine.settings)

(def default-code-point-limit (* 3 1024 1024))

(def default-settings
  {:label "reader"
   :parse-comments? false
   :code-point-limit default-code-point-limit
   :use-marks? true
   :version-fn
   (fn [[major minor :as version]]
     (if (= major 1)
       version
       (throw
        (ex-info (str "version " major "." minor " is not supported")
                 {:stage :parser
                  :version version}))))})

(defn normalize [settings]
  (let [settings (merge default-settings (or settings {}))]
    (when-not (string? (:label settings))
      (throw (ex-info "label must be a string"
                      {:stage :settings :setting :label})))
    (when-not (and (integer? (:code-point-limit settings))
                   (pos? (:code-point-limit settings)))
      (throw (ex-info "code-point-limit must be a positive integer"
                      {:stage :settings :setting :code-point-limit})))
    (when-not (ifn? (:version-fn settings))
      (throw (ex-info "version-fn must be callable"
                      {:stage :settings :setting :version-fn})))
    settings))
