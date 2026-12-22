package witness

// كود الخادم مابيدخلش التطبيق
func serverCmd(cmd, _, _ string, _ []string) { die("%s: على الخادم بس", cmd) }
