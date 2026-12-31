# Local preflight shared by the installer and the destructive kind reset.
# Keep diagnostics independent of the YAML, key and certificate contents.
require 'yaml'
require 'uri'
require 'openssl'

def check(condition)
  abort 'Invalid agent profile. Check connection fields, key and optional CA files.' unless condition
end

def validate_tree(node)
  if node.mapping?
    keys = node.children.each_slice(2).map(&:first)
    check(keys.all?(&:scalar?) && keys.map(&:value).uniq.length == keys.length)
  end
  node.children&.each { |child| validate_tree(child) }
end

RESTRICTED = %r{
  auth|credential|secret|password|token|key|provider|endpoint|apibase|url|proxy|env|profile|home|
  host|address|server|runtimedir|configdir|configpath|security|login|account|headers|hooks|plugin|
  command|mcpserver|extension|includeconfig|backend|gateway|^models$|catalog|region|bedrock|vertex|foundry
}x

def validate_settings(value)
  if value.is_a?(Hash)
    value.each do |name, child|
      field = name.to_s.downcase.gsub(/[^a-z0-9]/, '')
      check(!field.empty? && !field.match?(RESTRICTED))
      validate_settings(child)
    end
  elsif value.is_a?(Array)
    value.each { |child| validate_settings(child) }
  end
end

def text(value)
  check(value.is_a?(String) && !value.strip.empty? && value == value.strip && !value.match?(/[[:cntrl:]]/))
  value
end

def read_file(name)
  check(text(name).match?(/\A[A-Za-z0-9_.-]+\z/) && name != 'profile.yaml')
  check(File.file?(name) && !File.symlink?(name))
  check(File.size(name).between?(1, 1024 * 1024))
  File.binread(name)
end

begin
  path = ARGV.fetch(0)
  check(File.basename(path) == 'profile.yaml' && File.file?(path) && !File.symlink?(path))
  Dir.chdir(File.dirname(path))
  yaml = File.read('profile.yaml')
  stream = YAML.parse_stream(yaml)
  check(stream.children.size == 1)
  validate_tree(stream)
  profile = YAML.safe_load(yaml)
  check(profile.is_a?(Hash) && (profile.keys - %w[qwen gigacode claude codex]).empty?)
  files = ['profile.yaml']
  profile.each_value do |section|
    check(section.is_a?(Hash) && (section.keys - %w[connection settings]).empty?)
    check(section.fetch('settings', {}).is_a?(Hash))
    validate_settings(section['settings'])
    next unless section.key?('connection')

    connection = section.fetch('connection')
    check(connection.is_a?(Hash) && (connection.keys - %w[baseUrl apiKeyFile defaultModel caFile]).empty?)
    uri = URI.parse(text(connection.fetch('baseUrl')))
    check(uri.is_a?(URI::HTTPS) && uri.host && uri.port.between?(1, 65535) &&
          !uri.userinfo && !uri.query && !uri.fragment)
    text(connection.fetch('defaultModel'))
    key = connection.fetch('apiKeyFile')
    check(read_file(key).match?(/\A[!-~]+(?:\r?\n)?\z/))
    files << key
    if connection.key?('caFile')
      ca = connection.fetch('caFile')
      pem = read_file(ca)
      certs = pem.scan(/-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----/m)
      check(!certs.empty? && certs.join.gsub(/\s/, '') == pem.gsub(/\s/, ''))
      certs.each { |cert| OpenSSL::X509::Certificate.new(cert) }
      files << ca
    end
  end
  check(files.size > 1 && (Dir.children('.') - files).empty?)
rescue StandardError
  abort 'Cannot validate agent profile. Supply profile.yaml and its files in a private directory.'
end
