#pragma once

#include "CoreMinimal.h"
#include "GameFramework/HUD.h"
#include "Optics.h"
#include "Panels.generated.h"

class ACompanion;
class APlace;
class UMaterialInstanceDynamic;
class UMaterialInterface;
class UTexture2D;
class UTextureRenderTarget2D;

/** One of the pictures that are being drawn for HARIS. */
struct FPane
{
	UTextureRenderTarget2D* Film = nullptr;
	FString Id;
	FString Agent;
	FString What;         // the view and the style, in words
	EStyle Style = EStyle::Ordinary;
	bool bSmall = false;
	double Dark = 0;
};

/**
 * What lies over the window. While HARIS wants pictures that is a screen of panels: those same pictures straight from the
 * graphics card, one large and the others beside it, with a map and what is known of the vehicle. The window then draws no
 * scene of its own, so it costs next to nothing. V switches to the free view of Viewer.cpp and back.
 * Command line: -Free to start with the free view, as -Follow and -View do as well. -Shots=<folder> for a picture of the
 * window every 3 seconds, whatever it shows.
 */
UCLASS()
class APanels : public AHUD
{
	GENERATED_BODY()

public:
	virtual void BeginPlay() override;
	virtual void Tick(float DeltaSeconds) override;
	virtual void DrawHUD() override;

	/** Whether they cover the window, so that nothing has to be drawn behind them. */
	bool AreShown() const { return bWanted && bAny; }
	static bool AreShown(const UWorld* World);

private:
	void DrawPane(const FPane& Pane, const FBox2D& At, bool bLarge);
	void DrawMap(const FBox2D& At, const FString& Marked);
	void DrawFigures(const FBox2D& At, const FPane& Pane);
	void Words(const FString& Text, double X, double Y, const FLinearColor& Colour, float Scale = 1);
	void Chart(const APlace& Place);

	UPROPERTY()
	TObjectPtr<ACompanion> Companion;
	UPROPERTY()
	TObjectPtr<UMaterialInterface> Look;
	UPROPERTY()
	TMap<FString, TObjectPtr<UMaterialInstanceDynamic>> Looks; // for the styles that aren't as the graphics card drew them
	UPROPERTY()
	TObjectPtr<UTexture2D> Ground;                             // the map: woods, water and buildings
	TWeakObjectPtr<const APlace> Charted;

	bool bWanted = true;
	bool bAny = false;
	double Seen = 0;                       // when there last was a picture, in seconds of real time
	FString Shots;
	int32 Shot = 0;
	double NextShot = 0;
	FString Chosen;                        // the large one, if somebody clicked on it
	TArray<TPair<FBox2D, FString>> Spots;  // where to click
};
