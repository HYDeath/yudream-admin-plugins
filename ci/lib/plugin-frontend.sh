# Only an explicitly headless module with no frontend sources may omit remote assets.
is_backend_only() {
  module_dir=$1
  module_name=$(basename "$module_dir")
  [ -f "$module_dir/pom.xml" ] &&
    grep -q '<plugin.backendOnly>true</plugin.backendOnly>' "$module_dir/pom.xml" &&
    [ ! -d "$module_dir/frontend" ] &&
    [ ! -d "$ROOT_DIR/yudream-frontend/packages/${module_name#yudream-}" ] &&
    ! grep -Eq '^[[:space:]]*frontend:' "$module_dir/src/main/resources/plugin.yml"
}

is_backend_only_jar() {
  case "$1" in
    "$ROOT_DIR"/dist/plugins/*.jar)
      # Flat release bundles no longer have a target/ parent to identify the module.
      for module in "$ROOT_DIR"/yudream-plugins/*; do
        case "${1##*/}" in
          "${module##*/}"-[0-9]*.jar) is_backend_only "$module"; return $? ;;
        esac
      done
      return 1 ;;
    *) is_backend_only "$(dirname "$(dirname "$1")")" ;;
  esac
}
