#pragma once

#include "CoreMinimal.h"
#include "GameFramework/HUD.h"
#include "Optics.h"
#include "Seat.h"
#include "Panels.generated.h"

class ACompanion;
class FFlying;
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
	EView View = EView::Nose;
	FRotator Way = FRotator::ZeroRotator; // where the camera looks, and how wide
	float Field = 70;
};

/**
 * What lies over the window. While HARIS wants pictures that is a screen of panels: those same pictures straight from the
 * graphics card, one large and the others beside it, with a map and what is known of the vehicle. The window then draws no
 * scene of its own, so it costs next to nothing. V switches to the free view of Viewer.cpp and back. F or Enter takes a vehicle, to fly it from here (Flying.h).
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
	/** Heading, horizon, speed and height over the picture of whoever flies. */
	void DrawHeadUp(const FBox2D& At, const FPane& Pane);
	/** Lines on a dark bar, centred. */
	void DrawNote(const TArray<FString>& Lines, double X, double Y, const FLinearColor& Colour, float Scale = 1);
	/** For tests, without anybody at the keyboard: -Fingers=5:Enter:0.1,7:W:3 presses keys, each after so many seconds and
	 * for so long; 9:Gamepad_RightY:2:0.8 moves a stick or the mouse by so much, and 11:0.9/0.2:0 puts the mouse there. The log says
	 * how long it takes from E to a picture that turns or rolls. */
	void PlayFingers(APlayerController& Player);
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
	TArray<TPair<FVector2D, FString>> Dots; // the vehicles on the map
	FBox2D Here = FBox2D(ForceInit);       // where the large picture is
	FString Picked;                        // the vehicle to fly next, if somebody clicked on one
	FString Showing;                       // the vehicle of the large picture
	TSharedPtr<FFlying> Flying;
	FString Flew;                          // what it had in the last frame
	struct FFinger { double From = 0, To = 0; FKey Key; double Much = 1; FVector2D At = FVector2D(-1); bool bDown = false, bDone = false; };
	bool FindMouse(const APlayerController& Player, FVector2D& At) const;
	FVector2D Pointer = FVector2D(-1);     // a test's mouse, as a part of the window
	double Pressed = 0;                    // when a test began to turn, and which way the camera looked
	FRotator Before = FRotator::ZeroRotator;
	bool bBefore = false;
	TArray<FFinger> Fingers;
	double FingersFrom = 0;
};
