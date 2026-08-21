package com.webobjects.appserver;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.webobjects.appserver._private.WODeployedBundle;
import com.webobjects.appserver._private.WOImageInfo;
import com.webobjects.appserver._private.WOURLValuedElementData;
import com.webobjects.foundation.NSArray;
import com.webobjects.foundation.NSBundle;
import com.webobjects.foundation.NSData;
import com.webobjects.foundation.NSDictionary;
import com.webobjects.foundation.NSForwardException;
import com.webobjects.foundation.NSLog;
import com.webobjects.foundation.NSMutableArray;
import com.webobjects.foundation.NSMutableDictionary;
import com.webobjects.foundation.NSPathUtilities;
import com.webobjects.foundation.NSPropertyListSerialization;
import com.webobjects.foundation._NSStringUtilities;
import com.webobjects.foundation.development.NSBundleInfo;

public class WOResourceManager {

	/**
	 * Used to parse handler paths. Handler paths are
	 * bundleName/bundleVersion/bundlePath. The bundle version is not strictly
	 * required and is ignored on the server side. However, it is there to
	 * improve client side caching.
	 */
	public static final Pattern REQUEST_HANDLER_PATH_PATTERN = Pattern.compile("^([^/]+)/([^/]+)/(.*)$");
	
	/**
	 * The original list of mime types in MIME.plist is incomplete. The default
	 * list adds an entry for svg, but if you need more you can initialize the
	 * resource manager with a more complete map of your own.
	 */
	public static final Supplier<Map<String,String>> DEFAULT_ADDITIONAL_MIME_TYPES = () -> {
		NSMutableDictionary<String, String> result = new NSMutableDictionary<>();
		result.setObjectForKey("image/svg+xml", "svg");
		return result;
	};

	private WODeployedBundle deployedBundle;
	
	private final NSDictionary<String, String> contentTypes;
	
	protected final ConcurrentHashMap<String, WOURLValuedElementData> cachedData = new ConcurrentHashMap<>();
	
	protected final ConcurrentHashMap<String, WOImageInfo> cachedImageInfo = new ConcurrentHashMap<>();

	public WOResourceManager() {
		this(DEFAULT_ADDITIONAL_MIME_TYPES);
	}
	
	public WOResourceManager(Supplier<Map<String,String>> additionalMimeTypes) {
		try(InputStream is = __getJavaWebObjectsResourceAsStream("MIME.plist")) {
			NSMutableDictionary<String,String> dict = Optional.of(is).map(_NSStringUtilities::stringFromInputStream).map(NSPropertyListSerialization::dictionaryForString).map(NSDictionary::mutableClone).get();
			dict.putAll(additionalMimeTypes.get());
			contentTypes = dict.immutableClone();
		} catch (IllegalStateException | IOException e) {
			NSLog.err.appendln("Unable to initialize content types list: " + e.getMessage());
			throw NSForwardException._runtimeExceptionForThrowable(e);
		}
	}
	
	public static InputStream __getJavaWebObjectsResourceAsStream(String name) throws IllegalStateException {
		Function<NSBundle, InputStream> inputStreamForName = bundle -> bundle.inputStreamForResourcePath(bundle.resourcePathForLocalizedResourceNamed(name, null));
		return Optional.of("JavaWebObjects")
				.map(NSBundle::bundleForName)
				.map(inputStreamForName)
				.orElseThrow(() -> new IllegalStateException("Unable to locate the \"JavaWebObjects\" bundle"));
	}
	
	private URL urlForHandlerPath(String handlerPath) {
		final URL result;
		Matcher matcher = REQUEST_HANDLER_PATH_PATTERN.matcher(handlerPath);
		if(matcher.matches()) {
			String framework = matcher.group(1);
			String bundlePath = matcher.group(3);
			WODeployedBundle bundle = _cachedBundleForFrameworkNamed(framework);
			result = bundle.nsBundle().pathURLForResourcePath(bundlePath);
		} else {
			result = null;
		}
		return result;
	}

	public WODeployedBundle _appProjectBundle() {
		if (deployedBundle == null) {
			deployedBundle = WODeployedBundle.deployedBundle();
		}
		return deployedBundle;
	}

	public void _cacheData(WOURLValuedElementData uved) {
		if(uved != null) {
			cachedData.put(uved.key(), uved);
		}
	}

	public WODeployedBundle _cachedBundleForFrameworkNamed(String aFrameworkName) {
		return Optional.ofNullable(aFrameworkName).map(WODeployedBundle::deployedBundleForFrameworkNamed).orElse(_appProjectBundle());
	}

	public WOURLValuedElementData _cachedDataForKey(String handlerPath) {
		final WOURLValuedElementData result;
		final URL bundleUrl;
		if(handlerPath == null) {
			result = null;
		} else if(cachedData.containsKey(handlerPath)) {
			result = cachedData.get(handlerPath);
		} else if((bundleUrl = urlForHandlerPath(handlerPath)) == null) {
			result = null;
		} else {
			String mimeType = contentTypeForResourceNamed(handlerPath);
			try(InputStream is = bundleUrl.openStream()) {
				NSData data = new NSData(is, 4096);
				WOURLValuedElementData uve = new WOURLValuedElementData(data, mimeType, handlerPath);
				_cacheData(uve);
				result = uve;
			}
			catch (IOException e) {
				throw NSForwardException._runtimeExceptionForThrowable(e);
			}
		}
		return result;
	}

	@Deprecated
	public String _completeURLForResourceNamed(String aResourceName, String aFrameworkName, NSArray<String> aLanguagesList, WORequest aRequest, boolean isSecure, int somePort) {
		throw new RuntimeException("not implemented");
	}

	public NSDictionary _contentTypesDictionary() {
		return contentTypes;
	}

	public NSArray _frameworkProjectBundles() {
		return NSBundle.frameworkBundles().stream()
				.map(NSBundle::name)
				.map(WODeployedBundle::deployedBundleForFrameworkNamed)
				.collect(NSMutableArray::new, NSMutableArray::add, NSMutableArray::addAll)
				.immutableClone();
	}

	public WOImageInfo _imageInfoForUrl(String imageUrl, String anImageName, String aFrameworkName, NSArray<String> aLanguageArray) {
		WOImageInfo imageInfo = cachedImageInfo.get(imageUrl);
		if(imageInfo == null) {
			String wr = "/" + WOApplication.application().resourceRequestHandlerKey() + "/";
			int idx = imageUrl.indexOf(wr);
			if (idx == -1 || !WOImageInfo.pathHasSupportedExtension(imageUrl)) {
				imageInfo = WOImageInfo.ImageInfoNotFoundMarker;
			} else {
				String handlerPath = imageUrl.substring(idx + wr.length());
				URL url = urlForHandlerPath(handlerPath);
				try {
					imageInfo = new WOImageInfo(url);
					cachedImageInfo.put(imageUrl, imageInfo);
				} catch (IOException e) {
					imageInfo = WOImageInfo.ImageInfoNotFoundMarker;
				}
			}
		}
		return imageInfo;
	}

	@Deprecated
	protected String _pathForResourceNamed(String aResourceName, String aFrameworkName, String aLanguageString, boolean refreshProjectOnCacheMiss) {
		throw new RuntimeException("not implemented");
	}

	@Deprecated
	public URL _pathURLForJavaClass(String javaClass) {
		throw new RuntimeException("not implemented");
	}

	/**
	 * Private (server side) absolute url to the resource.
	 */
	protected URL _pathURLForResourceNamed(String aResourceName, String aFrameworkName, String aLanguageString, boolean refreshProjectOnCacheMiss) {
		return _cachedBundleForFrameworkNamed(aFrameworkName).pathURLForResourceNamed(aResourceName, aLanguageString);
	}

	public byte[] bytesForResourceNamed(String aResourceName, String aFrameworkName, NSArray<String> aLanguagesList) {
		try(InputStream is = inputStreamForResourceNamed(aResourceName, aFrameworkName, aLanguagesList)) {
			return is == null ? null : _NSStringUtilities.bytesFromInputStream(is);
		} catch (IOException e) {
			throw NSForwardException._runtimeExceptionForThrowable(e);
		}
	}

	public String contentTypeForResourceNamed(String aResourcePath) {
		return Optional.ofNullable(aResourcePath)
				.map(NSPathUtilities::pathExtension)
				.map(String::toLowerCase)
				.map(contentTypes::get)
				.orElse("text/plain");
	}

	@Deprecated
	public String errorMessageUrlForResourceNamed(String aResourceName, String aFrameworkName) {
		throw new RuntimeException("not implemented");
	}

	public void flushDataCache() {
		cachedData.clear();
	}

	public InputStream inputStreamForResourceNamed(String aResourceName, String aFrameworkName, NSArray<String> aLanguagesList) {
		return _cachedBundleForFrameworkNamed(aFrameworkName).inputStreamForResourceNamed(aResourceName, aLanguagesList);
	}

	@Deprecated
	public String pathForResourceNamed(String aResourceName, String aFrameworkName, NSArray<String> aLanguagesList) {
		throw new RuntimeException("not implemented");
	}

	/**
	 * Private (server side) absolute url to the resource.
	 * @param aResourceName
	 * @param aFrameworkName
	 * @param aLanguagesList
	 * @return
	 */
	public URL pathURLForResourceNamed(String aResourceName, String aFrameworkName, NSArray<String> aLanguagesList) {
		return Optional.ofNullable(_cachedBundleForFrameworkNamed(aFrameworkName))
				.map(b -> b.pathURLForResourceNamed(aResourceName, aLanguagesList))
				.orElse(null);
	}

	public void removeDataForKey(String aKey, WOSession aSession) {
		if(aKey != null) {
			cachedData.remove(aKey);
		}
	}

	public void setData(NSData someData, String key, String type, WOSession aSession) {
		_cacheData(new WOURLValuedElementData(someData, type, key));
	}

	public String stringForKey(String aKey, String aTableName, String aDefaultValue, String aFrameworkName, NSArray<String> aLanguagesList) {
		throw new RuntimeException("not implemented");
	}

	public String toString() {
		return "<" + this.getClass().getName() + ">";
	}

	/**
	 * Public relative URL
	 * @param aResourceName
	 * @param aFrameworkName
	 * @param aLanguagesList
	 * @param aRequest
	 * @return
	 */
	public String urlForResourceNamed(String aResourceName, String aFrameworkName, NSArray<String> aLanguagesList, WORequest aRequest) {
		final WOApplication application = WOApplication.application();
		WODeployedBundle bundle = _cachedBundleForFrameworkNamed(aFrameworkName);
		String bundlePath = bundle.relativePathForResource(aResourceName, aLanguagesList);
		String version = (String) bundle.nsBundle().infoDictionary().objectForKey(NSBundleInfo.CF_BUNDLE_SHORT_VERSION_STRING_KEY);
		StringBuilder sb = new StringBuilder()
				.append(application.adaptorPath())
				.append("/")
				.append(application.name())
				.append(".woa")
				.append("/")
				.append(application.resourceRequestHandlerKey())
				.append("/")
				.append(bundle.nsBundle().name())
				.append("/")
				.append(version)
				.append("/")
				.append(bundlePath);
		return sb.toString();
	}

}
