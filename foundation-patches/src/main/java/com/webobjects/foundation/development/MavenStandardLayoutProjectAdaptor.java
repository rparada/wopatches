package com.webobjects.foundation.development;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.webobjects.foundation.NSDictionary;
import com.webobjects.foundation.NSForwardException;
import com.webobjects.foundation.NSLog;
import com.webobjects.foundation.NSNestedProperties;
import com.webobjects.foundation.NSPropertyListSerialization;

/**
 * IDE/m2e development for vermilingua/wolifecycle projects using the standard Maven
 * {@code src/main/*} layout ({@code dir.components}, {@code dir.woresources}, and
 * {@code dir.webserverResources} in {@code build.properties}).
 */
public class MavenStandardLayoutProjectAdaptor implements NSBundleAdaptorProvider {

	private static final String DEFAULT_COMPONENTS = "src/main/components";
	private static final String DEFAULT_WORESOURCES = "src/main/woresources";
	private static final String DEFAULT_WEBSERVER_RESOURCES = "src/main/webserver-resources";

	@Override
	public String adaptorBundlePath(final FileSystem fs, final String bundlePath) {
		return locateAdaptorBundlePath(fs, bundlePath)
				.orElseThrow(() -> new IllegalArgumentException("No Maven WO project for path: " + bundlePath));
	}

	@Override
	public NSBundleInfo bundleInfoFromFileSystem(final FileSystem fs, final Path fsBundlePath) {
		for (final Path infoPath : infoPlistCandidates(fsBundlePath)) {
			if (Files.isRegularFile(infoPath)) {
				try {
					final String infoString = Files.readAllLines(infoPath).stream()
							.collect(StringBuilder::new, StringBuilder::append, StringBuilder::append).toString();
					final NSDictionary dict = NSPropertyListSerialization.dictionaryForString(infoString);
					return NSBundleInfo.forDictionary(dict);
				} catch (final IOException e) {
					throw new RuntimeException("Exception loading Info.plist", e);
				}
			}
		}
		return NSBundleInfo.forDictionary(synthesizedInfoDictionary(fsBundlePath));
	}

	@Override
	public Stream<String> classNamesForFileSystem(final FileSystem fs, final Path fsBundlePath) {
		final Path walkPath = fsBundlePath.resolve("target/classes/");
		if (!Files.isDirectory(walkPath)) {
			return Stream.empty();
		}
		try {
			return Files.walk(walkPath).filter(Files::isRegularFile)
					.filter(p -> p.getFileName().toString().endsWith(".class")).map(Path::toString)
					.map(name -> name.substring(walkPath.toString().length() + 1, name.length() - ".class".length()))
					.map(name -> name.replace('/', '.')).map(String::intern);
		} catch (final IOException e) {
			throw NSForwardException._runtimeExceptionForThrowable(e);
		}
	}

	@Override
	public Path fsBundlePath(final FileSystem fs, final String adaptorBundlePath) {
		return fs.getPath(adaptorBundlePath);
	}

	@Override
	public boolean isAdaptable(final FileSystem fs, final String bundlePath) {
		final Optional<String> projectPath = locateAdaptorBundlePath(fs, bundlePath);
		if (!projectPath.isPresent()) {
			return false;
		}
		final Path projectRoot = fs.getPath(projectPath.get());
		final Boolean layout = MavenFluffyBunnyProjectAdaptor.fluffyBunnyFromPhysicalLayout(projectRoot);
		final boolean isAdaptable = Boolean.FALSE.equals(layout) && isWoBundleProject(projectRoot);
		if (isAdaptable) {
			System.setProperty("NSProjectBundleEnabled", "true");
		}
		return isAdaptable;
	}

	@Override
	public Properties propertiesForFileSystem(final FileSystem fs, final Path fsBundlePath) {
		final Path propsPath = woresourcesPath(fsBundlePath).resolve("Properties");
		final NSNestedProperties nested = new NSNestedProperties(null);
		try (InputStream propertiesStream = Files.newInputStream(propsPath)) {
			nested.load(propertiesStream);
		} catch (final NoSuchFileException e) {
			if (NSLog._debugLoggingAllowedForLevelAndGroups(NSLog.DebugLevelDetailed,
					NSLog.DebugGroupResources | NSLog.DebugGroupWebObjects)) {
				NSLog.debug.appendln(e.getMessage());
			}
		} catch (final IOException e) {
			throw NSForwardException._runtimeExceptionForThrowable(e);
		}
		return nested;
	}

	@Override
	public List<Path> resourcePathsForFileSystem(final FileSystem fs, final Path fsBundlePath) {
		final Properties buildProperties = readBuildProperties(fsBundlePath);
		final List<Path> paths = new ArrayList<>();
		paths.add(fsBundlePath.resolve(folder(buildProperties, "dir.components", DEFAULT_COMPONENTS)));
		paths.add(woresourcesPath(fsBundlePath));
		paths.add(fsBundlePath.resolve(
				folder(buildProperties, "dir.webserverResources", DEFAULT_WEBSERVER_RESOURCES)));
		return paths;
	}

	private static List<Path> infoPlistCandidates(final Path projectRoot) {
		final List<Path> paths = new ArrayList<>();
		paths.add(projectRoot.resolve("target/classes/Info.plist"));
		paths.add(woresourcesPath(projectRoot).resolve("Info.plist"));
		return paths;
	}

	private static Path woresourcesPath(final Path projectRoot) {
		final Properties buildProperties = readBuildProperties(projectRoot);
		return projectRoot.resolve(folder(buildProperties, "dir.woresources", DEFAULT_WORESOURCES));
	}

	private static String folder(final Properties buildProperties, final String key, final String defaultValue) {
		if (buildProperties == null) {
			return defaultValue;
		}
		final String value = buildProperties.getProperty(key);
		return value == null || value.isBlank() ? defaultValue : value.trim();
	}

	private static Optional<String> locateAdaptorBundlePath(final FileSystem fs, final String bundlePath) {
		Path currentPath = fs.getPath(bundlePath);
		if (Files.isRegularFile(currentPath)) {
			currentPath = currentPath.getParent();
		}
		while (currentPath != null) {
			if (Files.isRegularFile(currentPath.resolve("pom.xml"))) {
				return Optional.of(currentPath.toString());
			}
			currentPath = currentPath.getParent();
		}
		return Optional.empty();
	}

	private static boolean isWoBundleProject(final Path projectRoot) {
		final Properties buildProperties = readBuildProperties(projectRoot);
		if (buildProperties != null) {
			if (buildProperties.getProperty("framework.name") != null) {
				return true;
			}
			final String projectType = buildProperties.getProperty("project.type");
			if ("framework".equals(projectType) || "application".equals(projectType)) {
				return true;
			}
			if (projectType == null && buildProperties.getProperty("project.name") != null) {
				return true;
			}
		}
		final String packaging = readMavenPackaging(projectRoot.resolve("pom.xml"));
		return "woapplication".equals(packaging) || "woframework".equals(packaging);
	}

	private static Properties readBuildProperties(final Path projectRoot) {
		Path buildPropertiesFile = projectRoot.resolve("woantbuild.properties");
		if (!Files.isRegularFile(buildPropertiesFile)) {
			buildPropertiesFile = projectRoot.resolve("build.properties");
		}
		if (!Files.isRegularFile(buildPropertiesFile)) {
			return null;
		}
		final Properties buildProperties = new Properties();
		try (InputStream in = Files.newInputStream(buildPropertiesFile)) {
			buildProperties.load(in);
			return buildProperties;
		} catch (final IOException e) {
			NSLog.out.appendln("NSBundle: Can't read " + buildPropertiesFile + " (" + e + ")");
			return null;
		}
	}

	private static String readMavenPackaging(final Path pomFile) {
		if (!Files.isRegularFile(pomFile)) {
			return null;
		}
		try {
			final String pom = new String(Files.readAllBytes(pomFile), StandardCharsets.UTF_8);
			final int start = pom.indexOf("<packaging>");
			if (start < 0) {
				return null;
			}
			final int end = pom.indexOf("</packaging>", start);
			if (end < 0) {
				return null;
			}
			return pom.substring(start + "<packaging>".length(), end).trim();
		} catch (final IOException e) {
			NSLog.out.appendln("NSBundle: Can't read " + pomFile + " (" + e + ")");
			return null;
		}
	}

	private static NSDictionary<String, Object> synthesizedInfoDictionary(final Path projectRoot) {
		final Properties buildProperties = readBuildProperties(projectRoot);
		Boolean isApplication = null;
		String projectName = null;
		String principalClass = null;

		if (buildProperties != null) {
			projectName = buildProperties.getProperty("framework.name");
			if (projectName != null) {
				isApplication = Boolean.FALSE;
			} else {
				projectName = buildProperties.getProperty("application.name");
				if (projectName != null) {
					isApplication = Boolean.TRUE;
				} else {
					projectName = buildProperties.getProperty("project.name");
					if ("framework".equals(buildProperties.getProperty("project.type"))) {
						isApplication = Boolean.FALSE;
					} else if ("application".equals(buildProperties.getProperty("project.type"))) {
						isApplication = Boolean.TRUE;
					}
				}
			}
			principalClass = buildProperties.getProperty("principalClass");
		}

		if (isApplication == null) {
			final String packaging = readMavenPackaging(projectRoot.resolve("pom.xml"));
			if ("woapplication".equals(packaging)) {
				isApplication = Boolean.TRUE;
			} else if ("woframework".equals(packaging)) {
				isApplication = Boolean.FALSE;
			}
		}

		if (projectName == null) {
			projectName = projectRoot.getFileName().toString();
		}
		if (isApplication == null) {
			isApplication = Boolean.FALSE;
		}

		final com.webobjects.foundation.NSMutableDictionary<String, Object> info = new com.webobjects.foundation.NSMutableDictionary<>();
		info.setObjectForKey(projectName, NSBundleInfo.NS_EXECUTABLE_KEY);
		info.setObjectForKey(projectName, NSBundleInfo.CF_BUNDLE_EXECUTABLE_KEY);
		info.setObjectForKey(isApplication ? "APPL" : "FMWK", NSBundleInfo.CF_BUNDLE_PACKAGE_TYPE_KEY);
		info.setObjectForKey("true", NSBundleInfo.HAS_WOCOMPONENTS_KEY);
		if (principalClass != null) {
			info.setObjectForKey(principalClass, NSBundleInfo.NS_PRINCIPAL_CLASS_KEY);
		}
		info.setObjectForKey("1.0.0", NSBundleInfo.CF_BUNDLE_SHORT_VERSION_STRING_KEY);
		info.setObjectForKey("1.0.0", NSBundleInfo.CF_BUNDLE_VERSION_KEY);
		return info;
	}
}