package com.sableos.cli.command;

import com.sableos.provider.ProvidersProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.PropertySourceLoader;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

/**
 * 轻命令使用的 Provider 配置快照。
 *
 * <p>只保留 provider 名与默认模型，不输出任何凭证。配置来源与 Spring 一样按优先级合并：系统属性/环境变量 → 外部 YAML/properties → classpath
 * {@code application.yaml}；同时支持工作区根下的 {@code application/sableos} 配置。
 */
final class CliProviders {

  private static final String PROVIDERS_KEY = "sableos.providers";
  private static final String LOCATION_SEPARATOR = ",";
  private static final String OPTIONAL_PREFIX = "optional:";
  private static final String FILE_PREFIX = "file:";
  private static final String CLASSPATH_PREFIX = "classpath:";
  private static final String PROPERTIES_SUFFIX = ".properties";
  private static final String[] CONFIG_NAMES = {
    "application.yaml", "application.yml", "application.properties",
    "sableos.yaml", "sableos.yml", "sableos.properties"
  };

  private final Map<String, String> defaultModels;

  private CliProviders(Map<String, String> defaultModels) {
    this.defaultModels = Map.copyOf(defaultModels);
  }

  static CliProviders load() {
    return of(loadProviders());
  }

  static List<ProvidersProperties.Provider> loadProviders() {
    StandardEnvironment environment = new StandardEnvironment();
    MutablePropertySources sources = environment.getPropertySources();
    for (Path path : configFiles(environment)) {
      addFileIfPresent(sources, path);
    }
    addClasspathIfPresent(sources, "/application.yaml");
    addClasspathIfPresent(sources, "/application.yml");
    addClasspathIfPresent(sources, "/application.properties");
    try {
      Binder binder =
          new Binder(
              ConfigurationPropertySources.get(environment),
              new PropertySourcesPlaceholdersResolver(environment));
      List<ProvidersProperties.Provider> providers =
          binder
              .bind(PROVIDERS_KEY, Bindable.listOf(ProvidersProperties.Provider.class))
              .orElse(List.of());
      return providers;
    } catch (RuntimeException e) {
      throw new IllegalStateException("读取 provider 配置失败，请检查 application/sableos 配置", e);
    }
  }

  static CliProviders of(List<ProvidersProperties.Provider> providers) {
    Map<String, String> defaults = new LinkedHashMap<>();
    for (ProvidersProperties.Provider provider : providers) {
      if (provider.name() != null && !provider.name().isBlank()) {
        String name = provider.name().trim();
        String model = provider.defaultModel() == null ? "" : provider.defaultModel().trim();
        defaults.put(name, model);
      }
    }
    return new CliProviders(defaults);
  }

  Set<String> names() {
    return Set.copyOf(defaultModels.keySet());
  }

  Map<String, String> defaultModels() {
    return defaultModels;
  }

  private static List<Path> configFiles(StandardEnvironment environment) {
    List<Path> files = new ArrayList<>();
    addAdditionalLocations(files, environment.getProperty("spring.config.additional-location"));
    Path workspace = Workspace.root().toAbsolutePath().normalize();
    addNames(files, workspace);
    addNames(files, workspace.resolve("config"));
    Path current = Path.of("").toAbsolutePath().normalize();
    addNames(files, current.resolve("config"));
    addNames(files, current);
    return files;
  }

  private static void addAdditionalLocations(List<Path> files, String value) {
    if (value == null || value.isBlank()) {
      return;
    }
    for (String raw : value.split(LOCATION_SEPARATOR)) {
      String location = raw.trim();
      while (location.startsWith(OPTIONAL_PREFIX)) {
        location = location.substring(OPTIONAL_PREFIX.length());
      }
      if (location.startsWith(FILE_PREFIX)) {
        location = location.substring(FILE_PREFIX.length());
      }
      if (location.isBlank() || location.startsWith(CLASSPATH_PREFIX)) {
        continue;
      }
      Path path = Path.of(location);
      if (Files.isDirectory(path)) {
        addNames(files, path);
      } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
        files.add(path);
      }
    }
  }

  private static void addNames(List<Path> files, Path directory) {
    for (String name : CONFIG_NAMES) {
      Path candidate = directory.resolve(name).normalize();
      if (Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
        files.add(candidate);
      }
    }
  }

  private static void addFileIfPresent(MutablePropertySources sources, Path path) {
    FileSystemResource resource = new FileSystemResource(path);
    addIfPresent(sources, "cli-file:" + path, resource);
  }

  private static void addClasspathIfPresent(MutablePropertySources sources, String location) {
    ClassPathResource resource = new ClassPathResource(location);
    addIfPresent(sources, "cli-classpath:" + location, resource);
  }

  private static void addIfPresent(MutablePropertySources sources, String name, Resource resource) {
    if (!resource.exists()) {
      return;
    }
    String filename = resource.getFilename();
    PropertySourceLoader loader =
        filename != null && filename.endsWith(PROPERTIES_SUFFIX)
            ? new PropertiesPropertySourceLoader()
            : new YamlPropertySourceLoader();
    try {
      List<PropertySource<?>> loaded = loader.load(name, resource);
      for (PropertySource<?> source : loaded) {
        sources.addLast(source);
      }
    } catch (IOException e) {
      throw new IllegalStateException("读取 provider 配置文件失败：" + name, e);
    }
  }
}
